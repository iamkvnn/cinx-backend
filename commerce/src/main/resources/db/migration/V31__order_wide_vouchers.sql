-- Do not silently broaden an existing promotion. Admins can explicitly reactivate it.
UPDATE voucher SET active = 0
WHERE id IN (SELECT voucher_id FROM voucher_target_rule);

DROP TABLE voucher_target_rule;
