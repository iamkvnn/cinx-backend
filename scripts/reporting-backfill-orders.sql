-- One-off, after reporting V8 is deployed: completes the admin dashboard history from commerce's own tables.
-- Needs commercedb and reportingdb on the same MySQL server; safe to run twice; only reads commercedb.

-- 1. when each paid order was placed and paid
UPDATE reportingdb.order_projection p
JOIN commercedb.commerce_order o ON o.id = p.order_id
SET p.placed_at = o.created_at, p.paid_at = o.paid_at
WHERE p.status = 'PAID';

-- 2. the lines of paid orders
INSERT INTO reportingdb.order_line_projection (id, order_id, course_id, title, allocated_amount, platform_fee_percent)
SELECT CONCAT(i.order_id, ':', i.course_id), i.order_id, i.course_id, i.title_snapshot,
       COALESCE(i.allocated_amount, i.price_snapshot), COALESCE(i.platform_fee_percent, 0)
FROM commercedb.commerce_order_item i
JOIN commercedb.commerce_order o ON o.id = i.order_id
WHERE o.status = 'PAID'
ON DUPLICATE KEY UPDATE title = VALUES(title), allocated_amount = VALUES(allocated_amount),
                        platform_fee_percent = VALUES(platform_fee_percent);

-- 3. the platform's share of each paid order that has lines
UPDATE reportingdb.order_projection p
JOIN (SELECT order_id, SUM(ROUND(allocated_amount * platform_fee_percent / 100, 2)) AS fee
      FROM reportingdb.order_line_projection GROUP BY order_id) l ON l.order_id = p.order_id
SET p.platform_fee = l.fee
WHERE p.status = 'PAID' AND p.platform_fee IS NULL;

-- 4. orders that were placed and never paid, so the totals and the payment rate count them
INSERT INTO reportingdb.order_projection (order_id, user_id, total_price, discounted, status, order_date, placed_at, updated_at)
SELECT o.id, o.user_id, o.original_amount, o.discount_amount, o.status, o.created_at, o.created_at, NOW(6)
FROM commercedb.commerce_order o
WHERE o.status IN ('PENDING', 'CANCELLED')
  AND NOT EXISTS (SELECT 1 FROM reportingdb.order_projection p WHERE p.order_id = o.id);
