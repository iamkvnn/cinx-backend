CREATE TABLE `scheduled_event` (
	`id` varchar(36) NOT NULL,
	`zone_id` varchar(36) NOT NULL,
	`owner_id` varchar(64) NOT NULL,
	`title` varchar(80) NOT NULL,
	`kind` varchar(16) NOT NULL,
	`starts_at` datetime(3) NOT NULL,
	`ends_at` datetime(3) NOT NULL,
	`status` varchar(16) NOT NULL,
	`created_at` datetime(3) NOT NULL,
	CONSTRAINT `scheduled_event_id` PRIMARY KEY(`id`)
);
--> statement-breakpoint
CREATE INDEX `idx_event_zone_time` ON `scheduled_event` (`zone_id`,`starts_at`);--> statement-breakpoint
CREATE INDEX `idx_event_time` ON `scheduled_event` (`status`,`ends_at`);