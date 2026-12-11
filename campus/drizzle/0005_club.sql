CREATE TABLE `club` (
	`id` varchar(36) NOT NULL,
	`owner_id` varchar(64) NOT NULL,
	`owner_name` varchar(64) NOT NULL,
	`title` varchar(48) NOT NULL,
	`subtitle` varchar(120) NOT NULL,
	`template` varchar(16) NOT NULL,
	`privacy` varchar(16) NOT NULL,
	`code` varchar(8),
	`last_entered_at` datetime(3) NOT NULL,
	`archived_at` datetime(3),
	`created_at` datetime(3) NOT NULL,
	`updated_at` datetime(3) NOT NULL,
	CONSTRAINT `club_id` PRIMARY KEY(`id`),
	CONSTRAINT `uk_club_code` UNIQUE(`code`)
);
--> statement-breakpoint
CREATE TABLE `club_ban` (
	`club_id` varchar(36) NOT NULL,
	`user_id` varchar(64) NOT NULL,
	`banned_at` datetime(3) NOT NULL,
	CONSTRAINT `club_ban_club_id_user_id_pk` PRIMARY KEY(`club_id`,`user_id`)
);
--> statement-breakpoint
CREATE TABLE `club_member` (
	`club_id` varchar(36) NOT NULL,
	`user_id` varchar(64) NOT NULL,
	`joined_at` datetime(3) NOT NULL,
	CONSTRAINT `club_member_club_id_user_id_pk` PRIMARY KEY(`club_id`,`user_id`)
);
--> statement-breakpoint
CREATE TABLE `club_pin` (
	`id` varchar(36) NOT NULL,
	`club_id` varchar(36) NOT NULL,
	`author_id` varchar(64) NOT NULL,
	`author_name` varchar(64) NOT NULL,
	`kind` varchar(8) NOT NULL,
	`text` varchar(200) NOT NULL,
	`url` varchar(1024),
	`created_at` datetime(3) NOT NULL,
	CONSTRAINT `club_pin_id` PRIMARY KEY(`id`)
);
--> statement-breakpoint
ALTER TABLE `quota_usage` MODIFY COLUMN `period` varchar(10) NOT NULL;--> statement-breakpoint
CREATE INDEX `idx_club_owner` ON `club` (`owner_id`,`archived_at`);--> statement-breakpoint
CREATE INDEX `idx_club_idle` ON `club` (`archived_at`,`last_entered_at`);--> statement-breakpoint
CREATE INDEX `idx_club_ban_user` ON `club_ban` (`user_id`);--> statement-breakpoint
CREATE INDEX `idx_club_member_user` ON `club_member` (`user_id`);--> statement-breakpoint
CREATE INDEX `idx_club_pin_club` ON `club_pin` (`club_id`,`created_at`);--> statement-breakpoint
CREATE INDEX `idx_club_pin_author` ON `club_pin` (`author_id`,`created_at`);