-- How a feature merges when a subject holds two plans (learner and creator): NULL keeps the type default
-- (ANY_TRUE for a boolean, MAX for a quota or limit). The CozX credit pool is the one key both lines carry; it adds up.
ALTER TABLE commerce_feature_registry ADD COLUMN composition VARCHAR(20) NULL;

UPDATE commerce_feature_registry SET composition = 'SUM' WHERE feature_key = 'assistant.credits';
