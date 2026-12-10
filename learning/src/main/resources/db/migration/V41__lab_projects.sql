-- LAB lessons of kind PROJECT graded by unit tests (coding labs, phase C): a stack, a tree of files, and the files a
-- learner's attempt and saved work carry. CODE labs keep stack_id and files null.

-- An id of contracts/labs/cinx-lab-stacks.yaml; null for CODE
ALTER TABLE lab_lesson ADD COLUMN stack_id VARCHAR(40) NULL;

-- One file of a PROJECT's draft. solution_content is the file itself unless the role is EDITABLE (then the reference
-- solution); starter_content is derived from the BEGIN/END SOLUTION markers unless starter_edited.
CREATE TABLE lab_project_file (
  id VARCHAR(36) NOT NULL,
  lesson_id VARCHAR(255) NOT NULL,
  path VARCHAR(400) NOT NULL,
  -- EDITABLE, READ_ONLY, VISIBLE_TEST, HIDDEN_TEST or STACK
  role VARCHAR(20) NOT NULL,
  solution_content MEDIUMTEXT NOT NULL,
  starter_content MEDIUMTEXT NULL,
  starter_edited BOOLEAN NOT NULL DEFAULT FALSE,
  position INT NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_lab_project_file_path (lesson_id, path),
  KEY idx_lab_project_file_lesson (lesson_id, position),
  CONSTRAINT fk_lab_project_file_lesson FOREIGN KEY (lesson_id) REFERENCES lab_lesson (lesson_id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- A PROJECT attempt's files and a PROJECT workspace's files, as a JSON object of path to content
ALTER TABLE lab_attempt ADD COLUMN files JSON NULL;
-- a project's workspace row uses the stack id as runtime_id, with an empty source
ALTER TABLE lab_workspace ADD COLUMN files JSON NULL;
