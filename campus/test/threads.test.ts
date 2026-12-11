import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import {
  boardAccess, boardPage, byActivity, cut, decodeCursor, encodeCursor, hourlyLimitReached, pageLimit, pinAsThread, postBody,
  REPLIES_PER_HOUR, replyPage, repliedRows, REPLY_PAGE, THREAD_PAGE, threadTitle, threadView, THREADS_PER_HOUR,
  type Reply, type Thread,
} from "../src/threads/rules.ts";

const at = (iso: string) => new Date(iso);
const thread = (id: string, last: string, extra: Partial<Thread> = {}): Thread => ({
  id, placeKind: "club", placeId: "c-1", authorId: "u-1", authorName: "Minh", title: "Ôn SQL", body: "Ai ôn chương 3?",
  pinned: false, locked: false, replyCount: 0, lastActivityAt: at(last), createdAt: at("2026-11-01T00:00:00Z"),
  editedAt: null, deletedAt: null, ...extra,
});
const reply = (id: string, created: string): Reply => ({
  id, threadId: "t-1", authorId: "u-2", authorName: "Lan", body: "Mình nữa", createdAt: at(created), editedAt: null, deletedAt: null,
});

test("a cursor round-trips and anything else is refused", () => {
  const c = { at: at("2026-11-10T08:00:00.123Z"), id: "0b6f2c1e-3c51-4c2a-9d0e-1f2a3b4c5d6e" };
  assert.deepEqual(decodeCursor(encodeCursor(c)), c);
  assert.equal(decodeCursor("not a cursor"), null);
  assert.equal(decodeCursor(Buffer.from("abc:id").toString("base64url")), null);
  assert.equal(decodeCursor(Buffer.from("123:bad id;").toString("base64url")), null);
  assert.equal(decodeCursor(42), null);
  assert.equal(decodeCursor(""), null);
});

test("a page size falls back on nonsense and never passes the maximum", () => {
  assert.equal(pageLimit(undefined, THREAD_PAGE), 20);
  assert.equal(pageLimit("10", THREAD_PAGE), 10);
  assert.equal(pageLimit("500", THREAD_PAGE), 50);
  assert.equal(pageLimit("0", REPLY_PAGE), 30);
  assert.equal(pageLimit("2.5", REPLY_PAGE), 30);
  assert.equal(pageLimit(["5"], REPLY_PAGE), 30);
});

test("the first page puts every pinned thread first, then the rest by latest activity", () => {
  const pinned = [thread("p-old", "2026-11-01T00:00:00Z", { pinned: true }), thread("p-new", "2026-11-09T00:00:00Z", { pinned: true })];
  const rest = [thread("a", "2026-11-10T09:00:00Z"), thread("b", "2026-11-10T08:00:00Z"), thread("c", "2026-11-10T07:00:00Z")];
  const page = boardPage(pinned, rest, 2);
  assert.deepEqual(page.items.map((t) => t.id), ["p-new", "p-old", "a", "b"]);
  assert.deepEqual(decodeCursor(page.nextCursor), { at: at("2026-11-10T08:00:00Z"), id: "b" });
  assert.equal(boardPage([], rest.slice(0, 2), 2).nextCursor, null);
});

test("threads with the same activity time are ordered by id, newest id first", () => {
  const same = "2026-11-10T08:00:00Z";
  assert.deepEqual([thread("a", same), thread("c", same), thread("b", same)].sort(byActivity).map((t) => t.id), ["c", "b", "a"]);
});

test("replies page oldest first with a cursor on the last one", () => {
  const rows = [reply("r1", "2026-11-10T08:00:00Z"), reply("r2", "2026-11-10T08:01:00Z"), reply("r3", "2026-11-10T08:02:00Z")];
  const page = replyPage(rows, 2);
  assert.deepEqual(page.items.map((r) => r.id), ["r1", "r2"]);
  assert.deepEqual(decodeCursor(page.nextCursor), { at: at("2026-11-10T08:01:00Z"), id: "r2" });
  assert.equal(replyPage(rows, 3).nextCursor, null);
});

test("who may read and write a board", () => {
  const zone = { kind: "zone", ownerId: "ins", privacy: null } as const;
  const pub = { kind: "club", ownerId: "o", privacy: "public" } as const;
  const priv = { kind: "club", ownerId: "o", privacy: "private" } as const;
  assert.deepEqual(boardAccess(zone, "ins", {}), { read: true, write: true, host: true });
  assert.deepEqual(boardAccess(zone, "u", { holdsCourse: true }), { read: true, write: true, host: false });
  assert.deepEqual(boardAccess(zone, "u", { holdsCourse: false }), { read: false, write: false, host: false });
  assert.deepEqual(boardAccess(pub, "u", {}), { read: true, write: false, host: false });
  assert.deepEqual(boardAccess(pub, "u", { member: true }), { read: true, write: true, host: false });
  assert.deepEqual(boardAccess(pub, "u", { member: true, banned: true }), { read: false, write: false, host: false });
  assert.deepEqual(boardAccess(priv, "u", {}), { read: false, write: false, host: false });
  assert.deepEqual(boardAccess(priv, "u", { member: true }), { read: true, write: true, host: false });
  assert.deepEqual(boardAccess(priv, "o", { banned: true }), { read: true, write: true, host: true });
});

test("titles and bodies are trimmed, sized and filtered; bodies keep their lines", () => {
  assert.equal(threadTitle("  Hỏi   về  SQL "), "Hỏi về SQL");
  assert.equal(threadTitle(""), null);
  assert.equal(threadTitle("ẩ".repeat(121)), null);
  assert.equal(threadTitle("ẩ".repeat(120)), "ẩ".repeat(120));
  assert.equal(threadTitle("đm bài này"), "** bài này");
  assert.equal(threadTitle(7), null);
  assert.equal(postBody("Dòng 1\r\n\r\n\r\n\tDòng  2 ", 4000), "Dòng 1\n\nDòng 2");
  assert.equal(postBody("ok\nshit happens", 4000), "ok\n**** happens");
  assert.equal(postBody("   \n ", 4000), null);
  assert.equal(postBody("x".repeat(2001), 2000), null);
  assert.equal(postBody("😀".repeat(2000), 2000), "😀".repeat(2000));
});

test("a list cuts the body to 280 characters, the thread page does not", () => {
  const t = thread("t", "2026-11-10T08:00:00Z", { body: "ổ".repeat(300), authorId: "me" });
  assert.equal([...threadView(t, "me", true).body].length, 280);
  assert.equal(threadView(t, "me", false).body.length, 300);
  assert.equal(threadView(t, "me", true).mine, true);
  assert.equal(threadView(t, "other", true).mine, false);
  assert.equal(threadView(t, "me", true).editedAt, null);
  assert.equal(cut("ab😀c", 3), "ab😀");
});

test("five threads and thirty replies an hour", () => {
  assert.equal(hourlyLimitReached("thread", THREADS_PER_HOUR - 1), false);
  assert.equal(hourlyLimitReached("thread", THREADS_PER_HOUR), true);
  assert.equal(hourlyLimitReached("reply", REPLIES_PER_HOUR - 1), false);
  assert.equal(hourlyLimitReached("reply", REPLIES_PER_HOUR), true);
});

test("a reply tells the thread's author, unless they replied themselves", () => {
  const now = at("2026-11-10T08:00:00Z");
  const t = thread("t-1", "2026-11-10T07:00:00Z");
  const [row] = repliedRows(t, { id: "r-1", authorId: "u-2", authorName: "Lan" }, now, "Lớp Thảo");
  assert.equal(row.routingKey, "campus.thread.replied");
  assert.equal(row.eventType, "CampusThreadReplied");
  assert.equal(row.eventVersion, 1);
  assert.equal(row.aggregateId, "t-1");
  assert.deepEqual(row.payload, {
    threadId: "t-1", replyId: "r-1", placeKind: "club", placeId: "c-1", title: "Ôn SQL", placeTitle: "Lớp Thảo", replierId: "u-2", replierName: "Lan",
    recipientIds: ["u-1"], occurredAt: "2026-11-10T08:00:00.000Z",
  });
  assert.deepEqual(repliedRows(t, { id: "r-2", authorId: "u-1", authorName: "Minh" }, now), []);
  const [unnamed] = repliedRows(t, { id: "r-3", authorId: "u-2", authorName: "Lan" }, now, "");
  assert.equal("placeTitle" in unnamed.payload, false);
});

test("a club pin becomes a pinned thread: a link's host or the note's start, then text and URL", () => {
  assert.deepEqual(pinAsThread({ kind: "link", text: "Slide chương 3", url: "https://docs.cinx.vn:8443/a?b=1#c" }),
    { title: "docs.cinx.vn:8443", body: "Slide chương 3\nhttps://docs.cinx.vn:8443/a?b=1#c" });
  assert.deepEqual(pinAsThread({ kind: "note", text: "Nhớ ôn chương 3", url: null }), { title: "Nhớ ôn chương 3", body: "Nhớ ôn chương 3" });
  const long = `${"ẩ".repeat(59)} tiếp`;
  assert.equal(pinAsThread({ kind: "note", text: long, url: "https://cinx.vn/x" }).title, "ẩ".repeat(59));
  assert.equal(pinAsThread({ kind: "note", text: long, url: "https://cinx.vn/x" }).body, `${long}\nhttps://cinx.vn/x`);
});

test("the migration carries every club pin over as a pinned thread with the pin's id", () => {
  const sql = readFileSync(new URL("../drizzle/0010_thread_board.sql", import.meta.url), "utf8");
  const insert = sql.slice(sql.indexOf("INSERT INTO `thread`"));
  assert.match(insert, /SELECT p\.`id`, 'club', p\.`club_id`/);
  assert.match(insert, /FROM `club_pin` p;/);
  assert.match(insert, /true, false, 0, p\.`created_at`, p\.`created_at`/);
  assert.match(insert, /TRIM\(LEFT\(p\.`text`, 60\)\)/);
  assert.match(sql, /ALTER TABLE `user_report` ADD `ref_kind` varchar\(8\)/);
  assert.match(sql, /ALTER TABLE `scheduled_event` ADD `course_id`/);
});
