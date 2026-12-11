import { boolean, datetime, index, int, json, mysqlTable, primaryKey, text, uniqueIndex, varchar } from "drizzle-orm/mysql-core";

/** A learner reported from inside a room; reviewed later, never acted on automatically. */
export const userReport = mysqlTable("user_report", {
  id: varchar("id", { length: 36 }).primaryKey(),
  reporterId: varchar("reporter_id", { length: 64 }).notNull(),
  targetId: varchar("target_id", { length: 64 }).notNull(),
  room: varchar("room", { length: 64 }).notNull(),
  reason: varchar("reason", { length: 32 }).notNull(),
  note: varchar("note", { length: 280 }),
  createdAt: datetime("created_at", { fsp: 3, mode: "date" }).notNull(),
  /** `thread` or `reply` for a report on a board post (`threads.ts`); null for a report about a person in a room. */
  refKind: varchar("ref_kind", { length: 8 }),
  refId: varchar("ref_id", { length: 36 }),
}, (table) => [index("idx_user_report_target").on(table.targetId, table.createdAt), index("idx_user_report_ref").on(table.refKind, table.refId)]);

/** An instructor's zone on the campus; one per instructor. Who may enter and how many come from learning and commerce. */
export const zone = mysqlTable("zone", {
  id: varchar("id", { length: 36 }).primaryKey(),
  ownerId: varchar("owner_id", { length: 64 }).notNull(),
  ownerName: varchar("owner_name", { length: 64 }).notNull(),
  title: varchar("title", { length: 60 }).notNull(),
  subtitle: varchar("subtitle", { length: 120 }).notNull(),
  createdAt: datetime("created_at", { fsp: 3, mode: "date" }).notNull(),
  updatedAt: datetime("updated_at", { fsp: 3, mode: "date" }).notNull(),
}, (table) => [uniqueIndex("uk_zone_owner").on(table.ownerId)]);

/** Uses of a metered campus feature per owner and calendar month or day (UTC), counted here against the plan's limit. */
export const quotaUsage = mysqlTable("quota_usage", {
  ownerId: varchar("owner_id", { length: 64 }).notNull(),
  featureKey: varchar("feature_key", { length: 160 }).notNull(),
  /** `YYYY-MM` for a monthly quota, `YYYY-MM-DD` for a daily one. */
  period: varchar("period", { length: 10 }).notNull(),
  used: int("used").notNull().default(0),
}, (table) => [primaryKey({ columns: [table.ownerId, table.featureKey, table.period] })]);

/** An event an instructor scheduled in their zone; scheduling spends one `campus.events.scheduled`. */
export const scheduledEvent = mysqlTable("scheduled_event", {
  id: varchar("id", { length: 36 }).primaryKey(),
  zoneId: varchar("zone_id", { length: 36 }).notNull(),
  ownerId: varchar("owner_id", { length: 64 }).notNull(),
  title: varchar("title", { length: 80 }).notNull(),
  kind: varchar("kind", { length: 16 }).notNull(),
  startsAt: datetime("starts_at", { fsp: 3, mode: "date" }).notNull(),
  endsAt: datetime("ends_at", { fsp: 3, mode: "date" }).notNull(),
  status: varchar("status", { length: 16 }).notNull(),
  createdAt: datetime("created_at", { fsp: 3, mode: "date" }).notNull(),
  /** When the 15-minute reminder went to the outbox; set once, so a second timer tick sends nothing. */
  reminderSentAt: datetime("reminder_sent_at", { fsp: 3, mode: "date" }),
  /** The owner's course the event is about, if any: then only that course's learners hear about it. */
  courseId: varchar("course_id", { length: 64 }),
  courseTitle: varchar("course_title", { length: 255 }),
}, (table) => [index("idx_event_zone_time").on(table.zoneId, table.startsAt), index("idx_event_time").on(table.status, table.endsAt)]);

/** A learner who rang the bell on a scheduled event: reminded 15 minutes before it starts, told if it is cancelled. */
export const eventReminder = mysqlTable("event_reminder", {
  eventId: varchar("event_id", { length: 36 }).notNull(),
  userId: varchar("user_id", { length: 64 }).notNull(),
  createdAt: datetime("created_at", { fsp: 3, mode: "date" }).notNull(),
}, (table) => [primaryKey({ columns: [table.eventId, table.userId] })]);

/** Events waiting to be published; written with the change they describe, sent by the relay (`relay.ts`). */
export const outbox = mysqlTable("outbox", {
  id: varchar("id", { length: 36 }).primaryKey(),
  eventType: varchar("event_type", { length: 80 }).notNull(),
  eventVersion: int("event_version").notNull(),
  routingKey: varchar("routing_key", { length: 120 }).notNull(),
  aggregateType: varchar("aggregate_type", { length: 40 }).notNull(),
  aggregateId: varchar("aggregate_id", { length: 64 }).notNull(),
  payload: json("payload").notNull(),
  occurredAt: datetime("occurred_at", { fsp: 3, mode: "date" }).notNull(),
  status: varchar("status", { length: 16 }).notNull(),
  attempts: int("attempts").notNull().default(0),
  nextAttemptAt: datetime("next_attempt_at", { fsp: 3, mode: "date" }).notNull(),
  publishedAt: datetime("published_at", { fsp: 3, mode: "date" }),
  lastError: varchar("last_error", { length: 500 }),
}, (table) => [index("idx_outbox_due").on(table.status, table.nextAttemptAt)]);

/** A learner's club; archived by its owner or after 60 days nobody entered. `code` is set only while it is private. */
export const club = mysqlTable("club", {
  id: varchar("id", { length: 36 }).primaryKey(),
  ownerId: varchar("owner_id", { length: 64 }).notNull(),
  ownerName: varchar("owner_name", { length: 64 }).notNull(),
  title: varchar("title", { length: 48 }).notNull(),
  subtitle: varchar("subtitle", { length: 120 }).notNull(),
  template: varchar("template", { length: 16 }).notNull(),
  privacy: varchar("privacy", { length: 16 }).notNull(),
  code: varchar("code", { length: 8 }),
  lastEnteredAt: datetime("last_entered_at", { fsp: 3, mode: "date" }).notNull(),
  archivedAt: datetime("archived_at", { fsp: 3, mode: "date" }),
  createdAt: datetime("created_at", { fsp: 3, mode: "date" }).notNull(),
  updatedAt: datetime("updated_at", { fsp: 3, mode: "date" }).notNull(),
}, (table) => [
  uniqueIndex("uk_club_code").on(table.code),
  index("idx_club_owner").on(table.ownerId, table.archivedAt),
  index("idx_club_idle").on(table.archivedAt, table.lastEnteredAt),
]);

/** Who joined a private club with its code or visited a public one at least once. */
export const clubMember = mysqlTable("club_member", {
  clubId: varchar("club_id", { length: 36 }).notNull(),
  userId: varchar("user_id", { length: 64 }).notNull(),
  joinedAt: datetime("joined_at", { fsp: 3, mode: "date" }).notNull(),
}, (table) => [primaryKey({ columns: [table.clubId, table.userId] }), index("idx_club_member_user").on(table.userId)]);

/** A user the owner banned: refused at the door and on the board until unbanned. */
export const clubBan = mysqlTable("club_ban", {
  clubId: varchar("club_id", { length: 36 }).notNull(),
  userId: varchar("user_id", { length: 64 }).notNull(),
  /** The name they had in the room when banned, for the owner's list; null for a ban made without one. */
  userName: varchar("user_name", { length: 64 }),
  bannedAt: datetime("banned_at", { fsp: 3, mode: "date" }).notNull(),
}, (table) => [primaryKey({ columns: [table.clubId, table.userId] }), index("idx_club_ban_user").on(table.userId)]);

/** A link or note pinned to a club's board. */
export const clubPin = mysqlTable("club_pin", {
  id: varchar("id", { length: 36 }).primaryKey(),
  clubId: varchar("club_id", { length: 36 }).notNull(),
  authorId: varchar("author_id", { length: 64 }).notNull(),
  authorName: varchar("author_name", { length: 64 }).notNull(),
  kind: varchar("kind", { length: 8 }).notNull(),
  text: varchar("text", { length: 200 }).notNull(),
  url: varchar("url", { length: 1024 }),
  createdAt: datetime("created_at", { fsp: 3, mode: "date" }).notNull(),
}, (table) => [index("idx_club_pin_club").on(table.clubId, table.createdAt), index("idx_club_pin_author").on(table.authorId, table.createdAt)]);

/** A post on a zone's or a club's board (`threads.ts`); `deleted_at` hides it and its replies. */
export const thread = mysqlTable("thread", {
  id: varchar("id", { length: 36 }).primaryKey(),
  /** `zone` or `club`. */
  placeKind: varchar("place_kind", { length: 8 }).notNull(),
  placeId: varchar("place_id", { length: 36 }).notNull(),
  authorId: varchar("author_id", { length: 64 }).notNull(),
  authorName: varchar("author_name", { length: 64 }).notNull(),
  title: varchar("title", { length: 120 }).notNull(),
  body: text("body").notNull(),
  pinned: boolean("pinned").notNull().default(false),
  locked: boolean("locked").notNull().default(false),
  /** Replies not deleted. */
  replyCount: int("reply_count").notNull().default(0),
  /** The thread's creation or its latest reply; the board sorts by it. */
  lastActivityAt: datetime("last_activity_at", { fsp: 3, mode: "date" }).notNull(),
  createdAt: datetime("created_at", { fsp: 3, mode: "date" }).notNull(),
  editedAt: datetime("edited_at", { fsp: 3, mode: "date" }),
  deletedAt: datetime("deleted_at", { fsp: 3, mode: "date" }),
}, (table) => [
  index("idx_thread_board").on(table.placeKind, table.placeId, table.pinned, table.lastActivityAt),
  index("idx_thread_author").on(table.authorId, table.createdAt),
]);

/** A reply under a thread, oldest first; `deleted_at` hides it. */
export const threadReply = mysqlTable("thread_reply", {
  id: varchar("id", { length: 36 }).primaryKey(),
  threadId: varchar("thread_id", { length: 36 }).notNull(),
  authorId: varchar("author_id", { length: 64 }).notNull(),
  authorName: varchar("author_name", { length: 64 }).notNull(),
  body: text("body").notNull(),
  createdAt: datetime("created_at", { fsp: 3, mode: "date" }).notNull(),
  editedAt: datetime("edited_at", { fsp: 3, mode: "date" }),
  deletedAt: datetime("deleted_at", { fsp: 3, mode: "date" }),
}, (table) => [index("idx_thread_reply_thread").on(table.threadId, table.createdAt), index("idx_thread_reply_author").on(table.authorId, table.createdAt)]);

/** A festive season on the campus (Tết, Trung thu, exam season, Noel): decor on the web and accessories to unlock. */
export const season = mysqlTable("season", {
  code: varchar("code", { length: 32 }).primaryKey(),
  nameVi: varchar("name_vi", { length: 80 }).notNull(),
  nameEn: varchar("name_en", { length: 80 }).notNull(),
  /** The window, half-open: active from `starts_at` until just before `ends_at` (UTC). */
  startsAt: datetime("starts_at", { fsp: 3, mode: "date" }).notNull(),
  endsAt: datetime("ends_at", { fsp: 3, mode: "date" }).notNull(),
  /** Accessory ids (`rules.ts` › `SEASONAL_ACCESSORIES`) a credited activity in the window unlocks. */
  accessories: json("accessories").$type<string[]>().notNull(),
}, (table) => [index("idx_season_window").on(table.startsAt, table.endsAt)]);

/** A seasonal accessory a user unlocked; kept for good, so it still works after its season. */
export const userUnlock = mysqlTable("user_unlock", {
  userId: varchar("user_id", { length: 64 }).notNull(),
  item: varchar("item", { length: 32 }).notNull(),
  /** The season it was first unlocked in. */
  seasonCode: varchar("season_code", { length: 32 }).notNull(),
  unlockedAt: datetime("unlocked_at", { fsp: 3, mode: "date" }).notNull(),
}, (table) => [primaryKey({ columns: [table.userId, table.item] })]);

/** A user's campus status line and whether friends may see where they are (`presence.ts`). */
export const userPref = mysqlTable("user_pref", {
  userId: varchar("user_id", { length: 64 }).primaryKey(),
  /** Already filtered and at most 60 characters; "" for none. */
  statusText: varchar("status_text", { length: 60 }).notNull().default(""),
  /** Hidden from friends' "online" list; people in the same room still see the status. */
  hidden: boolean("hidden").notNull().default(false),
  updatedAt: datetime("updated_at", { fsp: 3, mode: "date" }).notNull(),
});
