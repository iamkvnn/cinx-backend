ALTER TABLE assignment_lesson MODIFY COLUMN description TEXT;

-- Keep one reference per physical object within a lesson. Object keys are case sensitive.
DELETE duplicate_row FROM assignment_attachment duplicate_row
JOIN assignment_attachment kept
  ON kept.assignment_lesson_id = duplicate_row.assignment_lesson_id
 AND BINARY kept.file_key = BINARY duplicate_row.file_key
 AND kept.id < duplicate_row.id
WHERE duplicate_row.file_key IS NOT NULL AND duplicate_row.file_key <> '';

UPDATE quiz_lesson SET duration = NULL WHERE duration = 0;
