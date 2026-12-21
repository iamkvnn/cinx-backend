-- Store the curated lesson ids, learner-facing order and phase names for each featured path.
SET @featured_path_items_exists = (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = DATABASE()
    AND table_name = 'featured_learning_path'
    AND column_name = 'items'
);
SET @featured_path_items_migration = IF(
  @featured_path_items_exists = 0,
  'ALTER TABLE featured_learning_path ADD COLUMN items JSON NULL',
  'SELECT 1'
);
PREPARE featured_path_items_statement FROM @featured_path_items_migration;
EXECUTE featured_path_items_statement;
DEALLOCATE PREPARE featured_path_items_statement;
