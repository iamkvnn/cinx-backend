-- Gives commerce_outbox the columns of common's OutboxMessageBase, so commerce publishes through the shared relay.
ALTER TABLE commerce_outbox
  ADD COLUMN id VARCHAR(255) NULL FIRST,
  ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
  ADD COLUMN aggregate_type VARCHAR(255) NULL,
  ADD COLUMN updated_at DATETIME(6) NULL,
  CHANGE COLUMN payload payload_json LONGTEXT NOT NULL,
  MODIFY COLUMN last_error TEXT;

UPDATE commerce_outbox
SET id = event_id,
    aggregate_type = CASE event_type
      WHEN 'CommerceOrderPaid' THEN 'CommerceOrder'
      WHEN 'CommerceWishlistAdded' THEN 'WishlistItem'
      WHEN 'CommerceWishlistRemoved' THEN 'WishlistItem'
      WHEN 'commerce.subscription.entitlements.changed' THEN 'SubjectEntitlement'
      ELSE 'Commerce'
    END,
    routing_key = COALESCE(routing_key, CASE event_type
      WHEN 'CommerceOrderPaid' THEN 'commerce.order.paid'
      WHEN 'CommerceWishlistAdded' THEN 'commerce.wishlist.added'
      WHEN 'CommerceWishlistRemoved' THEN 'commerce.wishlist.removed'
      ELSE 'commerce.event'
    END),
    next_attempt_at = COALESCE(next_attempt_at, created_at),
    updated_at = COALESCE(published_at, created_at);

ALTER TABLE commerce_outbox
  MODIFY COLUMN id VARCHAR(255) NOT NULL,
  MODIFY COLUMN aggregate_type VARCHAR(255) NOT NULL,
  MODIFY COLUMN routing_key VARCHAR(180) NOT NULL,
  MODIFY COLUMN next_attempt_at DATETIME(6) NOT NULL,
  DROP PRIMARY KEY,
  ADD PRIMARY KEY (id),
  ADD CONSTRAINT uk_commerce_outbox_event UNIQUE (event_id);
