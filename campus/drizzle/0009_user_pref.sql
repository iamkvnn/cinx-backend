-- A user's campus status line and whether friends see where they are on the campus (presence.ts).
CREATE TABLE `user_pref` (
	`user_id` varchar(64) NOT NULL,
	`status_text` varchar(60) NOT NULL DEFAULT '',
	`hidden` boolean NOT NULL DEFAULT false,
	`updated_at` datetime(3) NOT NULL,
	CONSTRAINT `user_pref_user_id` PRIMARY KEY(`user_id`)
);
