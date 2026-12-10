import { randomUUID } from "node:crypto";
import amqp, { type ConfirmChannel } from "amqplib";
import type { Config } from "./config.js";
import { internalError } from "./grade.js";
import { MalformedMessage, parseJob } from "./job.js";
import type { LabRunCompleted, LabRunRequested } from "./types.js";

/** Topology from contracts/asyncapi/cinx-events.yaml (LabRunRequested consumed, LabRunCompleted published). */
export const TOPOLOGY = {
  requestExchange: "learning.events.exchange",
  requestKey: "learning.lab.run.requested",
  queue: "runner.lab-run.queue",
  deadLetterExchange: "dlx.exchange",
  deadLetterKey: "runner.lab-run.dlq",
  deadLetterQueue: "runner.lab-run.dlq",
  resultExchange: "cinx.domain.events",
  resultKey: "runner.lab.run.completed",
} as const;

/** A request queue: its routing key, its dead-letter queue, and the name it is bound under. */
export interface QueueSpec {
  queue: string;
  key: string;
  /** More routing keys the same queue is bound to. */
  extraKeys?: string[];
  deadLetterKey: string;
  deadLetterQueue: string;
}

/** The CODE queue and the PROJECT queue (`learning.lab.project-run.requested`, its own parallelism so a build never blocks a CODE run). */
export const CODE_QUEUE: QueueSpec = {
  queue: TOPOLOGY.queue,
  key: TOPOLOGY.requestKey,
  deadLetterKey: TOPOLOGY.deadLetterKey,
  deadLetterQueue: TOPOLOGY.deadLetterQueue,
};
export const PROJECT_QUEUE: QueueSpec = {
  queue: "runner.lab-project.queue",
  key: "learning.lab.project-run.requested",
  deadLetterKey: "runner.lab-project.dlq",
  deadLetterQueue: "runner.lab-project.dlq",
};

/** The ENVIRONMENT queue: session requests and session-bound runs, so a submit is never read before the START of its machine. */
export const SESSION_KEY = "learning.lab.session.requested";
export const SESSION_RUN_KEY = "learning.lab.session-run.requested";
export const SESSION_QUEUE: QueueSpec = {
  queue: "runner.lab-session.queue",
  key: SESSION_KEY,
  extraKeys: [SESSION_RUN_KEY],
  deadLetterKey: "runner.lab-session.dlq",
  deadLetterQueue: "runner.lab-session.dlq",
};
export const SESSION_UPDATED_KEY = "runner.lab.session.updated";

/** The standard event headers (EventHeaders in the AsyncAPI file). */
export function resultHeaders(result: LabRunCompleted, eventId: string, occurredAt: string) {
  return {
    eventId,
    eventType: "LabRunCompleted",
    eventVersion: 1,
    aggregateType: "LabAttempt",
    aggregateId: result.attemptId,
    occurredAt,
  };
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

  publish(result: LabRunCompleted): Promise<void> {
    return this.publishEvent(TOPOLOGY.resultKey, "LabRunCompleted", "LabAttempt", result.attemptId, result);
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
  run(job: LabRunRequested): Promise<LabRunCompleted>;
  publish(result: LabRunCompleted): Promise<void>;
  log(message: string): void;
  sleep?(ms: number): Promise<void>;
  now?(): Date;
}

const PUBLISH_ATTEMPTS = 3;
const PUBLISH_PAUSE_MS = 1000;
const REQUEUE_PAUSE_MS = 5000;

/**
 * One delivery, start to finish. A malformed message is nacked without requeue (the dead-letter queue); otherwise the
 * job is graded, the result is published and confirmed, and only then is the delivery acked. If the broker will not
 * confirm, the delivery goes back to the queue after a pause: learning dedups on the event id.
 */
export async function processDelivery(content: Buffer, io: DeliveryIo, deps: ProcessDeps): Promise<"acked" | "rejected" | "requeued"> {
  const sleep = deps.sleep ?? ((ms: number) => new Promise<void>((r) => setTimeout(r, ms)));
  let job: LabRunRequested;
  try {
    job = parseJob(content);
  } catch (err) {
    deps.log(`dropping a malformed message: ${err instanceof MalformedMessage ? err.message : String(err)}`);
    io.nack(false);
    return "rejected";
  }
  let result: LabRunCompleted;
  try {
    result = await deps.run(job);
  } catch (err) {
    deps.log(`attempt ${job.attemptId} failed unexpectedly: ${(err as Error)?.message ?? err}`);
    const at = (deps.now ?? (() => new Date()))().toISOString();
    result = internalError(job.attemptId, at, at);
  }
  for (let attempt = 1; attempt <= PUBLISH_ATTEMPTS; attempt++) {
    try {
      await deps.publish(result);
      io.ack();
      return "acked";
    } catch (err) {
      deps.log(`publishing the result of ${job.attemptId} failed (${attempt}/${PUBLISH_ATTEMPTS}): ${(err as Error)?.message ?? err}`);
      if (attempt < PUBLISH_ATTEMPTS) await sleep(PUBLISH_PAUSE_MS);
    }
  }
  await sleep(REQUEUE_PAUSE_MS);
  io.nack(true);
  return "requeued";
}

type Connection = Awaited<ReturnType<typeof amqp.connect>>;

/** The channel calls a queue's declaration needs; a fake in the tests records them. */
export interface DeclareChannel {
  assertExchange(name: string, type: string, options: object): Promise<unknown>;
  assertQueue(name: string, options: object): Promise<unknown>;
  bindQueue(queue: string, exchange: string, key: string): Promise<unknown>;
}

/** Declares the request exchange, the dead-letter exchange and queue, and the queue bound to its routing key. */
export async function declareQueue(channel: DeclareChannel, spec: QueueSpec) {
  await channel.assertExchange(TOPOLOGY.requestExchange, "topic", { durable: true });
  await channel.assertExchange(TOPOLOGY.deadLetterExchange, "direct", { durable: true });
  await channel.assertQueue(spec.deadLetterQueue, { durable: true });
  await channel.bindQueue(spec.deadLetterQueue, TOPOLOGY.deadLetterExchange, spec.deadLetterKey);
  await channel.assertQueue(spec.queue, {
    durable: true,
    arguments: { "x-dead-letter-exchange": TOPOLOGY.deadLetterExchange, "x-dead-letter-routing-key": spec.deadLetterKey },
  });
  await channel.bindQueue(spec.queue, TOPOLOGY.requestExchange, spec.key);
  for (const key of spec.extraKeys ?? []) await channel.bindQueue(spec.queue, TOPOLOGY.requestExchange, key);
}

/** A delivery the consumer hands to a custom handler instead of `processDelivery`. */
export interface IncomingMessage {
  content: Buffer;
  routingKey: string;
}

export interface ConsumerHooks {
  /** Handles one delivery (and must ack or nack it); the default is `processDelivery` of a LabRunRequested. */
  handler?: (msg: IncomingMessage, io: DeliveryIo, publisher: ResultPublisher) => Promise<unknown>;
}

/** The queue consumer: manual ack, prefetch = max parallel jobs, reconnecting with a growing pause. One per queue. */
export class LabRunConsumer {
  private connection: Connection | null = null;
  private stopping = false;
  private inflight = 0;
  private retryTimer: NodeJS.Timeout | null = null;
  private idle: (() => void) | null = null;
  private cancel: (() => Promise<unknown>) | null = null;
  connected = false;
  /** The confirm-channel publisher of the live connection, null while disconnected. */
  publisher: ResultPublisher | null = null;

  constructor(
    private readonly config: Config,
    private readonly spec: QueueSpec,
    private readonly prefetch: number,
    private readonly run: (job: LabRunRequested) => Promise<LabRunCompleted>,
    private readonly log: (message: string) => void = console.log,
    private readonly hooks: ConsumerHooks = {},
  ) {}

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
        this.publisher = null;
        this.connection = null;
        if (!this.stopping) this.retryTimer = setTimeout(() => void this.connect(Math.min(delay * 2, 30_000)), delay);
      });
      const consumeChannel = await connection.createChannel();
      const publishChannel = await connection.createConfirmChannel();
      await this.declare(consumeChannel, publishChannel);
      await consumeChannel.prefetch(this.prefetch);
      const publisher = new ResultPublisher(publishChannel);
      this.publisher = publisher;
      const { consumerTag } = await consumeChannel.consume(this.spec.queue, (msg) => {
        if (!msg) return;
        this.inflight++;
        const io: DeliveryIo = {
          ack: () => consumeChannel.ack(msg),
          nack: (requeue) => consumeChannel.nack(msg, false, requeue),
        };
        const handled = this.hooks.handler
          ? this.hooks.handler({ content: msg.content, routingKey: msg.fields.routingKey }, io, publisher)
          : processDelivery(msg.content, io, { run: this.run, publish: (r) => publisher.publish(r), log: this.log });
        handled
          .catch((err) => this.log(`delivery handler failed: ${(err as Error)?.message ?? err}`))
          .finally(() => {
            this.inflight--;
            if (this.inflight === 0) this.idle?.();
          });
      });
      this.cancel = () => consumeChannel.cancel(consumerTag);
      this.connected = true;
      this.log(`amqp connected; consuming ${this.spec.queue} with prefetch ${this.prefetch}`);
    } catch (err) {
      const e = err as NodeJS.ErrnoException;
      this.log(`amqp connect failed: ${e?.code ?? ''} ${e?.message ?? err}`.trim());
      this.connected = false;
      this.publisher = null;
      if (!this.stopping) this.retryTimer = setTimeout(() => void this.connect(Math.min(delay * 2, 30_000)), delay);
    }
  }

  private async declare(consume: Awaited<ReturnType<Connection["createChannel"]>>, publish: ConfirmChannel) {
    await declareQueue(consume, this.spec);
    await publish.assertExchange(TOPOLOGY.resultExchange, "topic", { durable: true });
  }

  /** Stops taking jobs, waits (up to `graceMs`) for the ones in flight to publish and ack, then closes. */
  async stop(graceMs = 30_000) {
    this.stopping = true;
    if (this.retryTimer) clearTimeout(this.retryTimer);
    await this.cancel?.().catch(() => undefined);
    if (this.inflight > 0) {
      await Promise.race([new Promise<void>((r) => (this.idle = r)), new Promise<void>((r) => setTimeout(r, graceMs))]);
    }
    await this.connection?.close().catch(() => undefined);
  }
}
