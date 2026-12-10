-- Least-privilege ENVIRONMENT labs (coding labs phase D.2): a machine profile and a recipe on the draft, and an admin review on
-- the release. Test-machine minutes need no table: they use learning_lab_minute_usage/hold under the period key 'TM:<yyyy-MM>'.

-- STANDARD (recipe, no root at runtime) or ROOT (setup script as root, learner sudo; Studio plan, admin-reviewed)
ALTER TABLE lab_lesson ADD COLUMN machine_profile VARCHAR(10) NOT NULL DEFAULT 'STANDARD';
-- packages, services, files and the learner script as JSON; null reads as an empty recipe
ALTER TABLE lab_lesson ADD COLUMN recipe JSON NULL;

-- A draft with a setup script keeps running it as root, so nothing changes behaviour silently; it needs the ROOT feature to be saved or released again.
UPDATE lab_lesson SET machine_profile = 'ROOT'
 WHERE kind = 'ENVIRONMENT' AND setup_script IS NOT NULL AND TRIM(setup_script) <> '';

-- NOT_REQUIRED, PENDING_REVIEW, APPROVED or REJECTED; a ROOT release stays VALIDATED until an admin decides
ALTER TABLE lab_release ADD COLUMN review_status VARCHAR(20) NOT NULL DEFAULT 'NOT_REQUIRED';
ALTER TABLE lab_release ADD COLUMN review_reason VARCHAR(1000) NULL;
ALTER TABLE lab_release ADD COLUMN reviewed_by VARCHAR(255) NULL;
ALTER TABLE lab_release ADD COLUMN reviewed_at DATETIME(6) NULL;
ALTER TABLE lab_release ADD COLUMN review_submitted_by VARCHAR(255) NULL;
ALTER TABLE lab_release ADD COLUMN review_submitted_at DATETIME(6) NULL;
ALTER TABLE lab_release ADD KEY idx_lab_release_review (review_status, review_submitted_at);
ALTER TABLE lab_release ADD KEY idx_lab_release_lesson_review (lesson_id, review_status);
