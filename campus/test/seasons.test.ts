import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { SEASONAL_ACCESSORIES, sanitizeLook } from "../src/rooms/rules.ts";
import { pickSeason, seasonAt, seasonView, unlockRows, type Season } from "../src/seasons.ts";

/** The seasons exactly as migration 0008 seeds them. */
function seeded(): Season[] {
  const sql = readFileSync(new URL("../drizzle/0008_seasons.sql", import.meta.url), "utf8");
  const row = /\('([^']+)', '([^']+)', '([^']+)', '([^']+)', '([^']+)', '(\[[^\]]*\])'\)/g;
  return [...sql.matchAll(row)].map(([, code, nameVi, nameEn, from, to, items]) => ({
    code, nameVi, nameEn,
    startsAt: new Date(`${from.replace(" ", "T")}Z`),
    endsAt: new Date(`${to.replace(" ", "T")}Z`),
    accessories: JSON.parse(items) as string[],
  }));
}
const at = (local: string) => new Date(`${local}+07:00`);
const SEASONS = seeded();
const codeAt = (local: string) => seasonAt(SEASONS, at(local))?.code ?? null;

test("the migration seeds the five seasons of 2026–2027 with known accessories", () => {
  assert.deepEqual(SEASONS.map((s) => s.code), ["noel-2026", "tet-2027", "exam-2027", "trung-thu-2027", "noel-2027"]);
  for (const s of SEASONS) {
    assert.ok(s.startsAt < s.endsAt, s.code);
    assert.ok(s.accessories.length >= 1 && s.accessories.length <= 2, s.code);
    for (const item of s.accessories) assert.ok((SEASONAL_ACCESSORIES as readonly string[]).includes(item), item);
  }
  const sorted = [...SEASONS].sort((a, b) => a.startsAt.getTime() - b.startsAt.getTime());
  for (let i = 1; i < sorted.length; i++) assert.ok(sorted[i - 1].endsAt <= sorted[i].startsAt, `${sorted[i - 1].code} overlaps ${sorted[i].code}`);
});

test("windows are whole local days in Asia/Ho_Chi_Minh around the festival", () => {
  assert.equal(codeAt("2026-12-14T23:59:59"), null);
  assert.equal(codeAt("2026-12-15T00:00:00"), "noel-2026");
  assert.equal(codeAt("2026-12-31T23:59:59"), "noel-2026");
  assert.equal(codeAt("2027-01-01T00:00:00"), null);
  // mùng 1 Tết Đinh Mùi is 2027-02-06
  assert.equal(codeAt("2027-01-27T00:00:00"), "tet-2027");
  assert.equal(codeAt("2027-02-06T12:00:00"), "tet-2027");
  assert.equal(codeAt("2027-02-13T23:59:59"), "tet-2027");
  assert.equal(codeAt("2027-02-14T00:00:00"), null);
  // the exam (estimated 11–12 June) is the window's last two days
  assert.equal(codeAt("2027-05-15T00:00:00"), "exam-2027");
  assert.equal(codeAt("2027-06-12T18:00:00"), "exam-2027");
  assert.equal(codeAt("2027-06-13T00:00:00"), null);
  // rằm tháng Tám is 2027-09-15; the window ends after the day after
  assert.equal(codeAt("2027-09-05T00:00:00"), "trung-thu-2027");
  assert.equal(codeAt("2027-09-15T20:00:00"), "trung-thu-2027");
  assert.equal(codeAt("2027-09-16T23:59:59"), "trung-thu-2027");
  assert.equal(codeAt("2027-09-17T00:00:00"), null);
  assert.equal(codeAt("2027-12-25T00:00:00"), "noel-2027");
});

test("a window holds its start and not its end; overlapping windows pick the one that started last", () => {
  const a: Season = { code: "a", nameVi: "A", nameEn: "A", startsAt: new Date("2027-01-01T00:00:00Z"), endsAt: new Date("2027-01-10T00:00:00Z"), accessories: [] };
  const b: Season = { ...a, code: "b", startsAt: new Date("2027-01-05T00:00:00Z"), endsAt: new Date("2027-01-20T00:00:00Z") };
  assert.equal(seasonAt([a, b], new Date("2027-01-01T00:00:00Z"))?.code, "a");
  assert.equal(seasonAt([a, b], new Date("2027-01-06T00:00:00Z"))?.code, "b");
  assert.equal(seasonAt([a, b], new Date("2027-01-20T00:00:00Z")), null);
  assert.equal(seasonAt([], new Date()), null);
});

test("the override is honoured only outside production and only for a known code", () => {
  const november = at("2026-11-10T09:00:00");
  assert.equal(pickSeason(SEASONS, november, "", false), null);
  assert.equal(pickSeason(SEASONS, november, "tet-2027", false)?.code, "tet-2027");
  assert.equal(pickSeason(SEASONS, november, "tet-2027", true), null);
  assert.equal(pickSeason(SEASONS, november, "summer-2030", false), null);
  assert.equal(pickSeason(SEASONS, at("2026-12-24T09:00:00"), "summer-2030", false)?.code, "noel-2026");
});

test("a credited activity unlocks each of the season's accessories once per user", () => {
  const tet = SEASONS.find((s) => s.code === "tet-2027")!;
  const now = at("2027-02-07T10:00:00");
  const rows = unlockRows(["u-1", "u-2", "u-1"], tet, now);
  assert.equal(rows.length, 4);
  assert.deepEqual(rows[0], { userId: "u-1", item: tet.accessories[0], seasonCode: "tet-2027", unlockedAt: now });
  assert.deepEqual(new Set(rows.map((r) => `${r.userId}:${r.item}`)).size, 4);
});

test("a seasonal accessory is worn only when unlocked; everyday ones need nothing", () => {
  const look = { skin: "#f1c27d", hair: "short", hairColor: "#4a3226", top: "#4f8fe8", bottom: "#2f3a56" };
  assert.equal(sanitizeLook({ ...look, accessory: "santa-hat" }).accessory, "none");
  assert.equal(sanitizeLook({ ...look, accessory: "santa-hat" }, new Set(["antlers"])).accessory, "none");
  assert.equal(sanitizeLook({ ...look, accessory: "santa-hat" }, new Set(["santa-hat"])).accessory, "santa-hat");
  // an accessory unlocked last Tết still works in November
  assert.equal(sanitizeLook({ ...look, accessory: "mai-blossom" }, new Set(["mai-blossom"])).accessory, "mai-blossom");
  assert.equal(sanitizeLook({ ...look, accessory: "glasses" }).accessory, "glasses");
  assert.equal(sanitizeLook({ ...look, accessory: "crown" }, new Set(["crown"])).accessory, "none");
});

test("the API names a season in the caller's language, Vietnamese by default", () => {
  const s = SEASONS[0];
  assert.deepEqual(seasonView(s), { code: "noel-2026", name: "Noel 2026", startsAt: "2026-12-14T17:00:00.000Z", endsAt: "2026-12-31T17:00:00.000Z", accessories: ["santa-hat", "antlers"] });
  assert.equal(seasonView(SEASONS[1], "en-US,en;q=0.9").name, "Lunar New Year 2027");
  assert.equal(seasonView(SEASONS[1], "vi-VN,vi;q=0.9,en;q=0.8").name, "Tết Nguyên đán 2027");
});
