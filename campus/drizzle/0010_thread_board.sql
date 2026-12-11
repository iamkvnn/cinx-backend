-- The community board: threads and replies per zone or club, a course on scheduled events, report targets on posts,
-- and the club pins carried over as pinned threads (club_pin stays, read by nothing, until a later cleanup).
CREATE TABLE `thread` (
	`id` varchar(36) NOT NULL,
	`place_kind` varchar(8) NOT NULL,
	`place_id` varchar(36) NOT NULL,
	`author_id` varchar(64) NOT NULL,
	`author_name` varchar(64) NOT NULL,
	`title` varchar(120) NOT NULL,
	`body` text NOT NULL,
	`pinned` boolean NOT NULL DEFAULT false,
	`locked` boolean NOT NULL DEFAULT false,
	`reply_count` int NOT NULL DEFAULT 0,
	`last_activity_at` datetime(3) NOT NULL,
	`created_at` datetime(3) NOT NULL,
	`edited_at` datetime(3),
	`deleted_at` datetime(3),
	CONSTRAINT `thread_id` PRIMARY KEY(`id`)
);
--> statement-breakpoint
CREATE TABLE `thread_reply` (
	`id` varchar(36) NOT NULL,
	`thread_id` varchar(36) NOT NULL,
	`author_id` varchar(64) NOT NULL,
	`author_name` varchar(64) NOT NULL,
	`body` text NOT NULL,
	`created_at` datetime(3) NOT NULL,
	`edited_at` datetime(3),
	`deleted_at` datetime(3),
	CONSTRAINT `thread_reply_id` PRIMARY KEY(`id`)
);
--> statement-breakpoint
ALTER TABLE `scheduled_event` ADD `course_id` varchar(64);--> statement-breakpoint
ALTER TABLE `scheduled_event` ADD `course_title` varchar(255);--> statement-breakpoint
ALTER TABLE `user_report` ADD `ref_kind` varchar(8);--> statement-breakpoint
ALTER TABLE `user_report` ADD `ref_id` varchar(36);--> statement-breakpoint
CREATE INDEX `idx_thread_board` ON `thread` (`place_kind`,`place_id`,`pinned`,`last_activity_at`);--> statement-breakpoint
CREATE INDEX `idx_thread_author` ON `thread` (`author_id`,`created_at`);--> statement-breakpoint
CREATE INDEX `idx_thread_reply_thread` ON `thread_reply` (`thread_id`,`created_at`);--> statement-breakpoint
CREATE INDEX `idx_thread_reply_author` ON `thread_reply` (`author_id`,`created_at`);--> statement-breakpoint
CREATE INDEX `idx_user_report_ref` ON `user_report` (`ref_kind`,`ref_id`);
--> statement-breakpoint
-- A pin becomes a pinned thread with the pin's id: title = a link's host, else the note's first 60 characters; body =
-- the text, then the URL on its own line (threads.ts > pinAsThread is the same mapping).
INSERT INTO `thread` (`id`, `place_kind`, `place_id`, `author_id`, `author_name`, `title`, `body`, `pinned`, `locked`, `reply_count`, `last_activity_at`, `created_at`)
SELECT p.`id`, 'club', p.`club_id`, p.`author_id`, p.`author_name`,
	LEFT(CASE WHEN p.`kind` = 'link' AND p.`url` IS NOT NULL AND p.`url` <> ''
		THEN SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(SUBSTRING_INDEX(p.`url`, '://', -1), '/', 1), '?', 1), '#', 1), '@', -1)
		ELSE TRIM(LEFT(p.`text`, 60)) END, 120),
	CONCAT_WS(CHAR(10 USING utf8mb4), p.`text`, NULLIF(p.`url`, '')),
	true, false, 0, p.`created_at`, p.`created_at`
FROM `club_pin` p;
