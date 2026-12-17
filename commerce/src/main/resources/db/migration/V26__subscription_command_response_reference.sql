-- A Stripe Checkout URL is longer than 255 characters, so the answer kept for a retried checkout did not fit.
ALTER TABLE subscription_command MODIFY COLUMN response_reference VARCHAR(2048);
