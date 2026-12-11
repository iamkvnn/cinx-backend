CREATE TABLE `event_reminder` (
	`event_id` varchar(36) NOT NULL,
	`user_id` varchar(64) NOT NULL,
	`created_at` datetime(3) NOT NULL,
	CONSTRAINT `event_reminder_event_id_user_id_pk` PRIMARY KEY(`event_id`,`user_id`)
);
--> statement-breakpoint
ALTER TABLE `scheduled_event` ADD `reminder_sent_at` datetime(3);