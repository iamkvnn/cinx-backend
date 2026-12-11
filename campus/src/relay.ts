import amqp, { type ConfirmChannel } from "amqplib";
import { and, asc, eq, inArray, lte } from "drizzle-orm";
import { config } from "./config.js";
import { db } from "./db/client.js";
import { outbox } from "./db/schema.js";

const EXCHANGE = "cinx.domain.events";
const BATCH = 50;
const TICK_MS = 2000;
// bounded retry: 5 s, 30 s, 2 min, then every 10 min until the eighth attempt fails
const BACKOFF_S = [5, 30, 120, 600, 600, 600, 600];
const MAX_ATTEMPTS = 8;

type Row = typeof outbox.$inferSelect;
type Outcome = { published: Row[]; failed: { row: Row; err: unknown }[] };

let connection: amqp.ChannelModel | null = null;
let channel: ConfirmChannel | null = null;
let timer: NodeJS.Timeout | null = null;
let busy = false;

/** Forgets the channel and closes its connection, so a broken one is not left open beside the next. */
async function reset() {
  const old = connection;
  connection = null;
  channel = null;
  await old?.close().catch(() => undefined);
}

async function connect() {
  const conn = await amqp.connect({ hostname: config.rabbit.host, port: config.rabbit.port, username: config.rabbit.user, password: config.rabbit.password });
  const forget = () => {
    if (connection === conn) connection = channel = null;
  };
  conn.on("close", forget);
  conn.on("error", forget);
  try {
    const ch = await conn.createConfirmChannel();
    await ch.assertExchange(EXCHANGE, "topic", { durable: true });
    connection = conn;
    return ch;
  } catch (err) {
    await conn.close().catch(() => undefined);
    throw err;
  }
}

/**
 * Publishes the rows and waits once for the broker to confirm the batch. Each row's own confirm callback says whether
 * it was acked, so a nack fails that row alone; rows the callbacks never reached count as failed with the batch error.
 */
export async function publishBatch(ch: Pick<ConfirmChannel, "publish" | "waitForConfirms">, rows: Row[]): Promise<Outcome> {
  const acked = new Map<string, unknown>();
  for (const row of rows) {
    ch.publish(EXCHANGE, row.routingKey, Buffer.from(JSON.stringify(row.payload)), {
      persistent: true,
      contentType: "application/json",
      messageId: row.id,
      timestamp: Math.floor(row.occurredAt.getTime() / 1000),
      headers: {
        eventId: row.id,
        eventType: row.eventType,
        eventVersion: row.eventVersion,
        aggregateType: row.aggregateType,
        aggregateId: row.aggregateId,
        occurredAt: row.occurredAt.toISOString(),
      },
    }, (err) => acked.set(row.id, err ?? null));
  }
  let batchErr: unknown = null;
  try {
    await ch.waitForConfirms();
  } catch (err) {
    batchErr = err;
  }
  const out: Outcome = { published: [], failed: [] };
  for (const row of rows) {
    const err = acked.has(row.id) ? acked.get(row.id) : (batchErr ?? new Error("no confirm"));
    if (err === null) out.published.push(row);
    else out.failed.push({ row, err });
  }
  return out;
}

/** Publishes due outbox rows with publisher confirms; a row is marked published only after the broker confirmed it. */
async function drain() {
  if (busy) return;
  busy = true;
  try {
    channel ??= await connect();
    const now = new Date();
    const rows = await db.select().from(outbox)
      .where(and(eq(outbox.status, "PENDING"), lte(outbox.nextAttemptAt, now)))
      .orderBy(asc(outbox.occurredAt)).limit(BATCH);
    if (!rows.length) return;
    const { published, failed } = await publishBatch(channel, rows);
    if (published.length) {
      await db.update(outbox).set({ status: "PUBLISHED", publishedAt: new Date(), lastError: null })
        .where(inArray(outbox.id, published.map((r) => r.id)));
    }
    for (const { row, err } of failed) {
      const attempts = row.attempts + 1;
      await db.update(outbox).set({
        attempts,
        status: attempts >= MAX_ATTEMPTS ? "FAILED" : "PENDING",
        nextAttemptAt: new Date(Date.now() + (BACKOFF_S[attempts - 1] ?? 600) * 1000),
        lastError: String((err as Error)?.message ?? err).slice(0, 500),
      }).where(eq(outbox.id, row.id));
    }
    // a failed batch is retried on a fresh connection
    if (failed.length) await reset();
  } catch (err) {
    // broker or database away: the rows stay pending and the next tick tries again
    await reset();
    console.warn(`outbox relay: ${(err as Error)?.message ?? err}`);
  } finally {
    busy = false;
  }
}

export function startRelay() {
  timer ??= setInterval(() => void drain(), TICK_MS);
}

/** Stops the timer and closes the broker connection, so the process can exit. */
export async function stopRelay() {
  if (timer) clearInterval(timer);
  timer = null;
  await reset();
}
