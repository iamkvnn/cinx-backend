-- Coding labs phase E: the CozX switch per lab, up to three labelled preview ports instead of one, and the time warnings
-- a session has already sent. The recipe's own app lives in the recipe JSON and needs no column.

-- whether learners may ask CozX in this lab; read live from the lesson, so turning it off takes effect at once
ALTER TABLE lab_lesson ADD COLUMN tutor_enabled BOOLEAN NOT NULL DEFAULT TRUE;

-- [{"port": 80, "label": "Trang web"}, ...] in tab order; null when the lab has no preview
ALTER TABLE lab_lesson ADD COLUMN preview_ports JSON NULL;
UPDATE lab_lesson
   SET preview_ports = JSON_ARRAY(JSON_OBJECT('port', preview_port, 'label', 'Xem trước'))
 WHERE preview_port IS NOT NULL;
ALTER TABLE lab_lesson DROP COLUMN preview_port;

-- the smallest "minutes left" warning sent for this session (10, then 2); null before the first
ALTER TABLE lab_session ADD COLUMN warned_minutes INT NULL;
