-- Seasons and the accessories they unlock. Windows are local days in Asia/Ho_Chi_Minh (UTC+7) stored in UTC,
-- half-open [starts_at, ends_at). Lunar dates must be checked again for every new year that is seeded.
-- Tết Đinh Mùi: mùng 1 Tết = 2027-02-06 (en.wikipedia.org/wiki/Tết, "Dates in the Vietnamese calendar";
--   baolamdong.vn/am-duong-lich-ngay-6-thang-2-nam-2027.html: 6/2/2027 = mồng 1 tháng Giêng Đinh Mùi). Window 27/1–13/2.
-- Trung thu: rằm tháng Tám = 2027-09-15 (baolamdong.vn/am-duong-lich-ngay-15-thang-9-nam-2027.html;
--   en.wikipedia.org/wiki/Tết_Trung_Thu). Window 5/9–16/9.
-- Exam season: the 2027 THPT exam dates are not published yet (checked 2026-11-10). ESTIMATE from the ministry's
--   school-year frame, exam "dự kiến diễn ra trong hai ngày 11 và 12/6 hằng năm" (baoquocte.vn, 2026-08-08,
--   bo-giao-duc-va-dao-tao-chot-khung-thoi-gian-nam-hoc-tu-2026-2027-429053). Window 15/5–12/6; move it once announced.
-- Noel: 15/12–31/12 each year.
CREATE TABLE `season` (
	`code` varchar(32) NOT NULL,
	`name_vi` varchar(80) NOT NULL,
	`name_en` varchar(80) NOT NULL,
	`starts_at` datetime(3) NOT NULL,
	`ends_at` datetime(3) NOT NULL,
	`accessories` json NOT NULL,
	CONSTRAINT `season_code` PRIMARY KEY(`code`)
);
--> statement-breakpoint
CREATE TABLE `user_unlock` (
	`user_id` varchar(64) NOT NULL,
	`item` varchar(32) NOT NULL,
	`season_code` varchar(32) NOT NULL,
	`unlocked_at` datetime(3) NOT NULL,
	CONSTRAINT `user_unlock_user_id_item_pk` PRIMARY KEY(`user_id`,`item`)
);
--> statement-breakpoint
CREATE INDEX `idx_season_window` ON `season` (`starts_at`,`ends_at`);
--> statement-breakpoint
INSERT INTO `season` (`code`, `name_vi`, `name_en`, `starts_at`, `ends_at`, `accessories`) VALUES
	('noel-2026', 'Noel 2026', 'Christmas 2026', '2026-12-14 17:00:00.000', '2026-12-31 17:00:00.000', '["santa-hat","antlers"]'),
	('tet-2027', 'Tết Nguyên đán 2027', 'Lunar New Year 2027', '2027-01-26 17:00:00.000', '2027-02-13 17:00:00.000', '["tet-turban","mai-blossom"]'),
	('exam-2027', 'Mùa thi tốt nghiệp THPT 2027', 'Exam season 2027', '2027-05-14 17:00:00.000', '2027-06-12 17:00:00.000', '["grad-cap","pencil"]'),
	('trung-thu-2027', 'Tết Trung thu 2027', 'Mid-Autumn Festival 2027', '2027-09-04 17:00:00.000', '2027-09-16 17:00:00.000', '["star-lantern","rabbit-ears"]'),
	('noel-2027', 'Noel 2027', 'Christmas 2027', '2027-12-14 17:00:00.000', '2027-12-31 17:00:00.000', '["santa-hat","antlers"]');
