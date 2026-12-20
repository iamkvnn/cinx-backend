-- Keep the Studio's 2,000 character text limit for answer choices and video questions in the database.
ALTER TABLE quiz_option
    MODIFY option_text VARCHAR(2000),
    MODIFY match_text VARCHAR(2000);

ALTER TABLE video_question
    MODIFY question_text VARCHAR(2000);

ALTER TABLE video_option
    MODIFY option_text VARCHAR(2000);
