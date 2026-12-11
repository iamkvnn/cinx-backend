import { randomUUID } from "node:crypto";
import { db } from "./db/client.js";
import { userReport } from "./db/schema.js";

export const REPORT_REASONS = ["spam", "harassment", "inappropriate", "other"] as const;

/** `refKind`/`refId` name the board post reported (`threads/`); a report about a person in a room has neither. */
export async function saveReport(r: {
  reporterId: string; targetId: string; room: string; reason: string; note: string | null; refKind?: "thread" | "reply"; refId?: string;
}) {
  await db.insert(userReport).values({ id: randomUUID(), ...r, createdAt: new Date() });
}
