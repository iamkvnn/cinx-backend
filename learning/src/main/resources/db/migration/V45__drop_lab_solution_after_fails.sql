-- Learners never see a lab's solution any more (coding labs phase E.2), so the setting that opened it after N failed
-- submissions goes. Releases stored before keep the field in their bundle JSON; the reader ignores it.
ALTER TABLE lab_lesson DROP COLUMN solution_after_fails;
