-- A chat permission starts one video per draft. Studio exports have no chat turn.
ALTER TABLE ai_lesson_build
    ADD COLUMN chat_turn_id VARCHAR(36) NULL,
    ADD UNIQUE KEY uk_ai_build_chat_turn (lesson_id, draft_id, chat_turn_id);
