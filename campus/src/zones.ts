import { randomUUID } from "node:crypto";
import { eq } from "drizzle-orm";
import { db } from "./db/client.js";
import { zone } from "./db/schema.js";

export type Zone = typeof zone.$inferSelect;

export async function findZone(id: string) {
  const [row] = await db.select().from(zone).where(eq(zone.id, id)).limit(1);
  return row ?? null;
}

export async function zoneOf(ownerId: string) {
  const [row] = await db.select().from(zone).where(eq(zone.ownerId, ownerId)).limit(1);
  return row ?? null;
}

export async function listZones(limit = 20) {
  return db.select().from(zone).orderBy(zone.createdAt).limit(limit);
}

/** Creates the owner's zone or renames it; one zone per instructor. */
export async function saveZone(owner: { userId: string; name: string }, fields: { title: string; subtitle: string }) {
  const now = new Date();
  const existing = await zoneOf(owner.userId);
  if (existing) {
    await db.update(zone).set({ ...fields, ownerName: owner.name, updatedAt: now }).where(eq(zone.id, existing.id));
    return { ...existing, ...fields, ownerName: owner.name, updatedAt: now };
  }
  const row = { id: randomUUID(), ownerId: owner.userId, ownerName: owner.name, ...fields, createdAt: now, updatedAt: now };
  await db.insert(zone).values(row);
  return row;
}
