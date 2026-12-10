-- Matches common's OutboxMessageBase (TEXT), which Hibernate's schema validation checks; V6 made both columns LONGTEXT.
ALTER TABLE commerce_outbox
  MODIFY COLUMN payload_json TEXT NOT NULL,
  MODIFY COLUMN headers_json TEXT;
