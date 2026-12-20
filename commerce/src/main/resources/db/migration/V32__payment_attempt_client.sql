-- The app a payment link returns to; rows from before this column stay NULL and are never reused.
ALTER TABLE payment_attempt ADD COLUMN client VARCHAR(10) NULL;
