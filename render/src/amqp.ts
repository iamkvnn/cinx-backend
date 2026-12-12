import { randomUUID } from "node:crypto";
import amqp, { type ConfirmChannel } from "amqplib";
import { invalidRequest } from "./outcome.js";
import type { Config } from "./config.js";
import { InvalidRequest, parseRequest } from "./request.js";
import type { BuildResult, LessonBuildProgress, LessonBuildRequested } from "./types.js";

/**
 * Topology from contracts/asyncapi/cinx-events.yaml (LessonBuildRequested consumed; Progress, Completed and Failed published).
 * `cancelKey` is not in the contract yet: learning publishes `{buildId}` on the request exchange to stop a running render.
 */
export const TOPOLOGY = {
  requestExchange: "learning.events.exchange",
  requestKey: "learning.lesson.build.requested",
  queue: "render.lesson-build.queue",
  deadLetterExchange: "dlx.exchange",
  deadLetterKey: "render.lesson-build.dlq",
  deadLetterQueue: "render.lesson-build.dlq",
  resultExchange: "cinx.domain.events",
  completedKey: "render.lesson.build.completed",
  failedKey: "render.lesson.build.failed",
  progressKey: "render.lesson.build.progress",
  cancelKey: "learning.lesson.build.cancel.requested",
} as const;

/** The build a `learning.lesson.build.cancel.requested` body names, or null when it names none. */
export function parseCancel(content: Buffer): string | null {
  try {
    const body = JSON.parse(content.toString("utf8")) as { buildId?: unknown };
    return typeof body?.buildId === "string" && body.buildId.length > 0 ? body.buildId : null;
  } catch {
    return null;
  }
}

/** Publishes results on a confirm channel: the promise resolves only after the broker confirmed a routable message. */
export class ResultPublisher {
  private readonly returned = new Set<string>();

  constructor(private readonly channel: ConfirmChannel, private readonly now: () => Date = () => new Date()) {
    channel.on("return", (msg) => {
      const id = msg.properties?.messageId;
      if (id) this.returned.add(id);
    });
  }

  publish(result: BuildResult): Promise<void> {
    const [key, eventType] = result.type === "completed" ? [TOPOLOGY.completedKey, "LessonBuildCompleted"] : [TOPOLOGY.failedKey, "LessonBuildFailed"];
    return this.publishEvent(key, eventType, "LessonBuild", result.event.buildId, result.event);
  }

  /** Any event on cinx.domain.events with the standard headers. */
  publishEvent(key: string, eventType: string, aggregateType: string, aggregateId: string, body: object): Promise<void> {
    const eventId = randomUUID();
    const occurredAt = this.now().toISOString();
    return new Promise<void>((resolve, reject) => {
      this.channel.publish(
        TOPOLOGY.resultExchange,
        key,
        Buffer.from(JSON.stringify(body)),
        {
          persistent: true,
          contentType: "application/json",
          messageId: eventId,
          timestamp: Math.floor(this.now().getTime() / 1000),
          mandatory: true,
          headers: { eventId, eventType, eventVersion: 1, aggregateType, aggregateId, occurredAt },
        },
        (err) => {
          if (err) return reject(err instanceof Error ? err : new Error(String(err)));
          if (this.returned.delete(eventId)) return reject(new Error("the event was unroutable: no queue is bound to it"));
          resolve();
        },
      );
    });
  }
}

export interface DeliveryIo {
  ack(): void;
  nack(requeue: boolean): void;
}

export interface ProcessDeps {
  run(request: LessonBuildRequested): Promise<BuildResult>;
  publish(result: BuildResult): Promise<void>;
  log(message: string): void;
  sleep?(ms: number): Promise<void>;
}

const PUBLISH_ATTEMPTS = 3;
const PUBLISH_PAUSE_MS = 1000;
const REQUEUE_PAUSE_MS = 5000;

/**
 * One delivery, start to finish. A body with no build id is nacked without requeue (the dead-letter queue); a request that
 * breaks the contract is answered INVALID_REQUEST; otherwise the build runs, its result is published and confirmed, and only
 * then is the delivery acked. If the broker will not confirm, the delivery goes back to the queue after a pause: learning
 * dedups on the event id.
 */
export async function processDelivery(content: Buffer, io: DeliveryIo, deps: ProcessDeps): Promise<"acked" | "rejected" | "requeued"> {
  const sleep = deps.sleep ?? ((ms: number) => new Promise<void>((r) => setTimeout(r, ms)));
  let result: BuildResult;
  let buildId: string;
  try {
    const request = parseRequest(content);
    buildId = request.buildId;
    try {
      result = await deps.run(request);
    } catch (err) {
      deps.log(`build ${buildId} failed unexpectedly: ${(err as Error)?.message ?? err}`);
      result = { type: "failed", event: { buildId, code: "RENDER_FAILED", message: String((err as Error)?.message ?? err).slice(0, 500) } };
    }
  } catch (err) {
    if (!(err instanceof InvalidRequest)) {
      deps.log(`dropping an unreadable message: ${(err as Error)?.message ?? err}`);
      io.nack(false);
      return "rejected";
    }
    buildId = err.buildId;
    deps.log(`build ${buildId} is invalid: ${err.message}`);
    result = invalidRequest(buildId, err.message);
  }
  for (let attempt = 1; attempt <= PUBLISH_ATTEMPTS; attempt++) {
    try {
      await deps.publish(result);
      io.ack();
      return "acked";
    } catch (err) {
      deps.log(`publishing the result of build ${buildId} failed (${attempt}/${PUBLISH_ATTEMPTS}): ${(err as Error)?.message ?? err}`);
      if (attempt < PUBLISH_ATTEMPTS) await sleep(PUBLISH_PAUSE_MS);
    }
  }
  await sleep(REQUEUE_PAUSE_MS);
  io.nack(true);
  return "requeued";
}

export type Connection = Awaited<ReturnType<typeof amqp.connect>>;

/** Something that takes its own channels on the build consumer's connection (the template import queue) on every connect. */
export interface ConnectionAttachment {
  attach(connection: Connection, track: <T>(work: () => Promise<T>) => Promise<T>): Promise<void>;
  detach(): Promise<void>;
}

/** The channel calls the queue's declaration needs; a fake in the tests records them. */
export interface DeclareChannel {
  assertExchange(name: string, type: string, options: object): Promise<unknown>;
  assertQueue(name: string, options: object): Promise<unknown>;
  bindQueue(queue: string, exchange: string, key: string): Promise<unknown>;
}

/** Declares the request exchange, the dead-letter exchange and queue, and the queue bound to its routing key. */
export async function declareQueue(channel: DeclareChannel) {
  await channel.assertExchange(TOPOLOGY.requestExchange, "topic", { durable: true });
  await channel.assertExchange(TOPOLOGY.deadLetterExchange, "direct", { durable: true });
  await channel.assertQueue(TOPOLOGY.deadLetterQueue, { durable: true });
  await channel.bindQueue(TOPOLOGY.deadLetterQueue, TOPOLOGY.deadLetterExchange, TOPOLOGY.deadLetterKey);
  await channel.assertQueue(TOPOLOGY.queue, {
    durable: true,
    arguments: { "x-dead-letter-exchange": TOPOLOGY.deadLetterExchange, "x-dead-letter-routing-key": TOPOLOGY.deadLetterKey },
  });
  await channel.bindQueue(TOPOLOGY.queue, TOPOLOGY.requestExchange, TOPOLOGY.requestKey);
}

/** The channel calls the cancel queue needs. */
export interface CancelChannel {
  assertQueue(name: string, options: object): Promise<{ queue: string }>;
  bindQueue(queue: string, exchange: string, key: string): Promise<unknown>;
}

/**
 * A private queue for this worker, bound to the cancel key: every worker hears every cancel and only the one running that
 * build acts on it. Exclusive and non-durable, so it disappears with the connection; a cancel sent while no worker is up is moot.
 */
export async function declareCancelQueue(channel: CancelChannel): Promise<string> {
  const { queue } = await channel.assertQueue("", { exclusive: true, durable: false, autoDelete: true });
  await channel.bindQueue(queue, TOPOLOGY.requestExchange, TOPOLOGY.cancelKey);
  return queue;
}

/** The queue consumer: manual ack, prefetch = max parallel builds, reconnecting with a growing pause. */
export class BuildConsumer {
  private connection: Connection | null = null;
  private stopping = false;
  private inflight = 0;
  private retryTimer: NodeJS.Timeout | null = null;
  private idle: (() => void) | null = null;
  private cancel: (() => Promise<unknown>) | null = null;
  private publisher: ResultPublisher | null = null;
  connected = false;

  constructor(
    private readonly config: Config,
    private readonly run: ProcessDeps["run"],
    private readonly log: (message: string) => void = console.log,
    /** Called with each result just before it is published (metrics). */
    private readonly onResult: (result: BuildResult) => void = () => undefined,
    /** Called with the build id of each cancel request heard on this worker's private queue. */
    private readonly onCancel: (buildId: string) => void = () => undefined,
    /** Consumers that share the connection but not the channel, prefetch or build slots. */
    private readonly attachments: ConnectionAttachment[] = [],
  ) {}

  /** Counts a piece of work as in flight, so `stop` waits for it. */
  private readonly track = async <T>(work: () => Promise<T>): Promise<T> => {
    this.inflight++;
    try {
      return await work();
    } finally {
      this.inflight--;
      if (this.inflight === 0) this.idle?.();
    }
  };

  /** Best effort: a progress event that cannot be sent is dropped, and nothing waits for it. */
  publishProgress(progress: LessonBuildProgress): void {
    this.publisher?.publishEvent(TOPOLOGY.progressKey, "LessonBuildProgress", "LessonBuild", progress.buildId, progress).catch((err) => this.log(`progress of build ${progress.buildId} not sent: ${(err as Error)?.message ?? err}`));
  }

  start() {
    void this.connect(1000);
  }

  private amqpTarget() {
    const r = this.config.rabbit;
    return r.url || { hostname: r.host, port: r.port, username: r.user, password: r.password };
  }

  private async connect(delay: number) {
    if (this.stopping) return;
    try {
      const connection = await amqp.connect(this.amqpTarget() as string);
      this.connection = connection;
      connection.on("error", (err: Error) => this.log(`amqp connection error: ${err.message}`));
      connection.on("close", () => {
        this.connected = false;
        this.connection = null;
        if (!this.stopping) this.retryTimer = setTimeout(() => void this.connect(Math.min(delay * 2, 30_000)), delay);
      });
      const consumeChannel = await connection.createChannel();
      const publishChannel = await connection.createConfirmChannel();
      await declareQueue(consumeChannel);
      await publishChannel.assertExchange(TOPOLOGY.resultExchange, "topic", { durable: true });
      await consumeChannel.prefetch(this.config.maxParallel);
      const publisher = new ResultPublisher(publishChannel);
      this.publisher = publisher;
      const cancelChannel = await connection.createChannel();
      const cancelQueue = await declareCancelQueue(cancelChannel);
      await cancelChannel.consume(
        cancelQueue,
        (msg) => {
          const buildId = msg ? parseCancel(msg.content) : null;
          if (buildId) this.onCancel(buildId);
        },
        { noAck: true },
      );
      const { consumerTag } = await consumeChannel.consume(TOPOLOGY.queue, (msg) => {
        if (!msg) return;
        this.inflight++;
        const io: DeliveryIo = { ack: () => consumeChannel.ack(msg), nack: (requeue) => consumeChannel.nack(msg, false, requeue) };
        processDelivery(msg.content, io, {
          run: this.run,
          publish: (r) => {
            this.onResult(r);
            return publisher.publish(r);
          },
          log: this.log,
        })
          .catch((err) => this.log(`delivery handler failed: ${(err as Error)?.message ?? err}`))
          .finally(() => {
            this.inflight--;
            if (this.inflight === 0) this.idle?.();
          });
      });
      this.cancel = () => consumeChannel.cancel(consumerTag);
      for (const attachment of this.attachments) await attachment.attach(connection, this.track);
      this.connected = true;
      this.log(`amqp connected; consuming ${TOPOLOGY.queue} with prefetch ${this.config.maxParallel}`);
    } catch (err) {
      const e = err as NodeJS.ErrnoException;
      this.log(`amqp connect failed: ${e?.code ?? ""} ${e?.message ?? err}`.trim());
      this.connected = false;
      if (!this.stopping) this.retryTimer = setTimeout(() => void this.connect(Math.min(delay * 2, 30_000)), delay);
    }
  }

  /** Stops taking builds, waits (up to `graceMs`) for the ones in flight to publish and ack, then closes. */
  async stop(graceMs = 30_000) {
    this.stopping = true;
    if (this.retryTimer) clearTimeout(this.retryTimer);
    await this.cancel?.().catch(() => undefined);
    for (const attachment of this.attachments) await attachment.detach().catch(() => undefined);
    if (this.inflight > 0) {
      await Promise.race([new Promise<void>((r) => (this.idle = r)), new Promise<void>((r) => setTimeout(r, graceMs))]);
    }
    await this.connection?.close().catch(() => undefined);
  }
}
