CREATE TABLE `user_report` (
	`id` varchar(36) NOT NULL,
	`reporter_id` varchar(64) NOT NULL,
	`target_id` varchar(64) NOT NULL,
	`room` varchar(64) NOT NULL,
	`reason` varchar(32) NOT NULL,
	`note` varchar(280),
	`created_at` datetime(3) NOT NULL,
	CONSTRAINT `user_report_id` PRIMARY KEY(`id`)
);
--> statement-breakpoint
CREATE INDEX `idx_user_report_target` ON `user_report` (`target_id`,`created_at`);