CREATE TABLE `outbox` (
	`id` varchar(36) NOT NULL,
	`event_type` varchar(80) NOT NULL,
	`event_version` int NOT NULL,
	`routing_key` varchar(120) NOT NULL,
	`aggregate_type` varchar(40) NOT NULL,
	`aggregate_id` varchar(64) NOT NULL,
	`payload` json NOT NULL,
	`occurred_at` datetime(3) NOT NULL,
	`status` varchar(16) NOT NULL,
	`attempts` int NOT NULL DEFAULT 0,
	`next_attempt_at` datetime(3) NOT NULL,
	`published_at` datetime(3),
	`last_error` varchar(500),
	CONSTRAINT `outbox_id` PRIMARY KEY(`id`)
);
--> statement-breakpoint
CREATE INDEX `idx_outbox_due` ON `outbox` (`status`,`next_attempt_at`);