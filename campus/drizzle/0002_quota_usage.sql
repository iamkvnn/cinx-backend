CREATE TABLE `quota_usage` (
	`owner_id` varchar(64) NOT NULL,
	`feature_key` varchar(160) NOT NULL,
	`period` varchar(7) NOT NULL,
	`used` int NOT NULL DEFAULT 0,
	CONSTRAINT `quota_usage_owner_id_feature_key_period_pk` PRIMARY KEY(`owner_id`,`feature_key`,`period`)
);
