-- The billing provider's customer of a subject, so every purchase of one account lands on one customer.
ALTER TABLE subscription_subject
  ADD COLUMN provider_customer_provider VARCHAR(40) NULL,
  ADD COLUMN provider_customer_ref VARCHAR(255) NULL;
