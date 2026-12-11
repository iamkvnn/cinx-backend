CREATE TABLE `zone` (
	`id` varchar(36) NOT NULL,
	`owner_id` varchar(64) NOT NULL,
	`owner_name` varchar(64) NOT NULL,
	`title` varchar(60) NOT NULL,
	`subtitle` varchar(120) NOT NULL,
	`created_at` datetime(3) NOT NULL,
	`updated_at` datetime(3) NOT NULL,
	CONSTRAINT `zone_id` PRIMARY KEY(`id`),
	CONSTRAINT `uk_zone_owner` UNIQUE(`owner_id`)
);
