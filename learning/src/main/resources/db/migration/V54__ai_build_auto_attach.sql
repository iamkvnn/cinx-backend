-- A video the author asked to have attached as soon as it is rendered.
ALTER TABLE ai_lesson_build
    ADD COLUMN attach_when_ready BOOLEAN NOT NULL DEFAULT FALSE;
