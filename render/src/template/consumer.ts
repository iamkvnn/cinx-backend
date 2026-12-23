import { ResultPublisher, type Connection, type DeclareChannel, type DeliveryIo } from "../amqp.js";
import { diagnostic, short } from "../outcome.js";
import type { ObjectStore } from "../store.js";
import type { BrandTemplateImportRequested, TemplateFailureCode, TemplateImportResult } from "../types.js";
import { autoMap } from "./map.js";
import { TemplateError } from "./ooxml.js";
import { readTemplate } from "./read.js";

/** Topology from contracts/asyncapi/cinx-events.yaml (BrandTemplateImportRequested consumed; Completed and Failed published). */
export const TEMPLATE_TOPOLOGY = {
  requestExchange: "learning.events.exchange",
  requestKey: "learning.brand-template.import.requested",
  queue: "render.template-import.queue",
  deadLetterExchange: "dlx.exchange",
  deadLetterKey: "render.template-import.dlq",
  deadLetterQueue: "render.template-import.dlq",
  resultExchange: "cinx.domain.events",
  completedKey: "render.brand-template.import.completed",
  failedKey: "render.brand-template.import.failed",
} as const;

/** An import request that cannot be answered: not JSON, or no template id to put on a result. It goes to the dead-letter queue. */
export class UnreportableImport extends Error {}

/** An import request that names its template but breaks the contract. */
export class InvalidImport extends Error {
  constructor(readonly templateId: string, message: string) {
    super(message);
  }
}

const nonEmpty = (v: unknown): v is string => typeof v === "string" && v.length > 0;

export function parseImportRequest(content: Buffer): BrandTemplateImportRequested {
  let raw: unknown;
  try {
    raw = JSON.parse(content.toString("utf8"));
  } catch {
    throw new UnreportableImport("body is not JSON");
  }
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) throw new UnreportableImport("body is not an object");
  const body = raw as Record<string, unknown>;
  if (!nonEmpty(body.templateId) || body.templateId.length > 36) throw new UnreportableImport("templateId is missing");
  const { templateId } = body;
  for (const key of ["ownerId", "sourceKey", "outputPrefix"] as const) if (!nonEmpty(body[key])) throw new InvalidImport(templateId, `${key} is missing`);
  return { templateId, ownerId: body.ownerId as string, sourceKey: body.sourceKey as string, outputPrefix: body.outputPrefix as string };
}

const failed = (templateId: string, code: TemplateFailureCode, message: string): TemplateImportResult => ({ type: "failed", event: { templateId, code, message: message.slice(0, 500) } });

/** Reads one template: downloads it, reads it as data, writes the images it extracted under `outputPrefix` and proposes the mapping. */
export async function importTemplate(request: BrandTemplateImportRequested, deps: { store: ObjectStore; log(message: string): void }): Promise<TemplateImportResult> {
  const { templateId } = request;
  let bytes: Uint8Array;
  try {
    bytes = await deps.store.get(request.sourceKey);
  } catch (err) {
    deps.log(`template ${templateId} could not be downloaded: ${diagnostic(err)}`);
    return failed(templateId, "READ_FAILED", `the template could not be downloaded: ${short(err)}`);
  }
  try {
    const read = await readTemplate(bytes, { outputPrefix: request.outputPrefix });
    for (const image of read.images) await deps.store.put(image.key, image.bytes, image.contentType);
    return {
      type: "completed",
      event: {
        templateId,
        aspect: read.aspect,
        layouts: read.layouts,
        mapping: autoMap(read.layouts, read.layoutTypes),
        theme: read.theme,
        replacedFonts: read.replacedFonts,
        warnings: read.warnings,
      },
    };
  } catch (err) {
    if (err instanceof TemplateError) {
      deps.log(`template ${templateId} refused: ${err.code}: ${err.message}`);
      return failed(templateId, err.code, err.message);
    }
    deps.log(`template ${templateId} could not be read: ${diagnostic(err)}`);
    return failed(templateId, "READ_FAILED", short(err));
  }
}

export interface ImportDeps {
  run(request: BrandTemplateImportRequested): Promise<TemplateImportResult>;
  publish(result: TemplateImportResult): Promise<void>;
  log(message: string): void;
  sleep?(ms: number): Promise<void>;
}

const PUBLISH_ATTEMPTS = 3;
const PUBLISH_PAUSE_MS = 1000;
const REQUEUE_PAUSE_MS = 5000;

/**
 * One import delivery, as `processDelivery` does for a build: a body with no template id is nacked without requeue, a request
 * that breaks the contract is answered READ_FAILED, and the delivery is acked only after the broker confirmed the result.
 */
export async function processImportDelivery(content: Buffer, io: DeliveryIo, deps: ImportDeps): Promise<"acked" | "rejected" | "requeued"> {
  const sleep = deps.sleep ?? ((ms: number) => new Promise<void>((r) => setTimeout(r, ms)));
  let result: TemplateImportResult;
  let templateId: string;
  try {
    const request = parseImportRequest(content);
    templateId = request.templateId;
    try {
      result = await deps.run(request);
    } catch (err) {
      deps.log(`template ${templateId} failed unexpectedly: ${diagnostic(err)}`);
      result = failed(templateId, "READ_FAILED", short(err));
    }
  } catch (err) {
    if (!(err instanceof InvalidImport)) {
      deps.log(`dropping an unreadable import request: ${diagnostic(err)}`);
      io.nack(false);
      return "rejected";
    }
    templateId = err.templateId;
    deps.log(`template ${templateId} import request is invalid: ${err.message}`);
    result = failed(templateId, "READ_FAILED", err.message);
  }
  for (let attempt = 1; attempt <= PUBLISH_ATTEMPTS; attempt++) {
    try {
      await deps.publish(result);
      io.ack();
      return "acked";
    } catch (err) {
      deps.log(`publishing the import result of template ${templateId} failed (${attempt}/${PUBLISH_ATTEMPTS}): ${diagnostic(err)}`);
      if (attempt < PUBLISH_ATTEMPTS) await sleep(PUBLISH_PAUSE_MS);
    }
  }
  await sleep(REQUEUE_PAUSE_MS);
  io.nack(true);
  return "requeued";
}

/** Declares the import queue with its dead-letter queue, bound to the request key. */
export async function declareTemplateQueue(channel: DeclareChannel) {
  const t = TEMPLATE_TOPOLOGY;
  await channel.assertExchange(t.requestExchange, "topic", { durable: true });
  await channel.assertExchange(t.deadLetterExchange, "direct", { durable: true });
  await channel.assertQueue(t.deadLetterQueue, { durable: true });
  await channel.bindQueue(t.deadLetterQueue, t.deadLetterExchange, t.deadLetterKey);
  await channel.assertQueue(t.queue, { durable: true, arguments: { "x-dead-letter-exchange": t.deadLetterExchange, "x-dead-letter-routing-key": t.deadLetterKey } });
  await channel.bindQueue(t.queue, t.requestExchange, t.requestKey);
}

export const publishImportResult = (publisher: ResultPublisher, result: TemplateImportResult) =>
  result.type === "completed"
    ? publisher.publishEvent(TEMPLATE_TOPOLOGY.completedKey, "BrandTemplateImportCompleted", "BrandTemplate", result.event.templateId, result.event)
    : publisher.publishEvent(TEMPLATE_TOPOLOGY.failedKey, "BrandTemplateImportFailed", "BrandTemplate", result.event.templateId, result.event);

/**
 * The import queue on its own channel with prefetch 1, so an import never waits behind a video. The build consumer owns the
 * connection and calls `attach` on every (re)connect.
 */
export class TemplateImportConsumer {
  private cancel: (() => Promise<unknown>) | null = null;

  constructor(private readonly deps: { store: ObjectStore; log(message: string): void; onResult?(result: TemplateImportResult): void }) {}

  async attach(connection: Connection, track: <T>(work: () => Promise<T>) => Promise<T>): Promise<void> {
    const channel = await connection.createChannel();
    const publishChannel = await connection.createConfirmChannel();
    await declareTemplateQueue(channel);
    await publishChannel.assertExchange(TEMPLATE_TOPOLOGY.resultExchange, "topic", { durable: true });
    await channel.prefetch(1);
    const publisher = new ResultPublisher(publishChannel);
    const { consumerTag } = await channel.consume(TEMPLATE_TOPOLOGY.queue, (msg) => {
      if (!msg) return;
      const io: DeliveryIo = { ack: () => channel.ack(msg), nack: (requeue) => channel.nack(msg, false, requeue) };
      void track(() =>
        processImportDelivery(msg.content, io, {
          run: (request) => importTemplate(request, this.deps),
          publish: (result) => {
            this.deps.onResult?.(result);
            return publishImportResult(publisher, result);
          },
          log: this.deps.log,
        }),
      ).catch((err) => this.deps.log(`import handler failed: ${diagnostic(err)}`));
    });
    this.cancel = () => channel.cancel(consumerTag);
    this.deps.log(`amqp connected; consuming ${TEMPLATE_TOPOLOGY.queue} with prefetch 1`);
  }

  async detach() {
    await this.cancel?.().catch(() => undefined);
    this.cancel = null;
  }
}
