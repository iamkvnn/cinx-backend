import assert from "node:assert/strict";
import { test } from "node:test";
import { ResultPublisher, type DeclareChannel, type DeliveryIo } from "../src/amqp.ts";
import type { ObjectStore } from "../src/store.ts";
import { declareTemplateQueue, importTemplate, parseImportRequest, processImportDelivery, publishImportResult, TEMPLATE_TOPOLOGY, type ImportDeps } from "../src/template/consumer.ts";
import type { TemplateImportResult } from "../src/types.ts";
import { contractValidators } from "./fixtures.ts";
import { buildTemplate, editPackage, picture, PNG_BYTES, standardLayouts } from "./template-fixtures.ts";

const validators = contractValidators();
const request = { templateId: "t-1", ownerId: "u-1", sourceKey: "brand/u-1/t-1/source.pptx", outputPrefix: "brand/u-1/t-1/images" };
const body = (over: Record<string, unknown> = {}) => Buffer.from(JSON.stringify({ ...request, ...over }));

function fakeStore(files: Record<string, Uint8Array>) {
  const puts: { key: string; contentType: string; bytes: number }[] = [];
  const store: ObjectStore = {
    put: async (key, bytes, contentType) => { puts.push({ key, contentType, bytes: bytes.byteLength }); },
    putFile: async () => 0,
    get: async (key) => {
      const f = files[key];
      if (!f) throw new Error(`no object ${key}`);
      return f;
    },
  };
  return { store, puts };
}

const branded = () => buildTemplate({
  layouts: [...standardLayouts().slice(0, 2), { name: "Branded", type: "obj", phs: [{ type: "title" }, { idx: 1 }], media: { rId2: "logo.png" }, shapes: picture(30, "rId2", [609600, 609600, 1219200, 685800]) }],
  parts: { "ppt/media/logo.png": PNG_BYTES },
});

test("a template is read, its images are written under the output prefix, and the result matches the contract", async () => {
  const { store, puts } = fakeStore({ [request.sourceKey]: await branded() });
  const result = await importTemplate(request, { store, log: () => {} });
  assert.equal(result.type, "completed");
  assert.ok(validators.templateCompleted(result.event), JSON.stringify(validators.templateCompleted.errors));
  const event = result.event as { templateId: string; layouts: { name: string }[]; mapping: unknown; replacedFonts: unknown[]; warnings: string[] };
  assert.equal(event.templateId, "t-1");
  assert.deepEqual(event.layouts.map((l) => l.name), ["Title Slide", "Title and Content", "Branded"]);
  assert.deepEqual(event.mapping, { title: 0, bullets: 1, code: 1, compare: 1, takeaway: 1 });
  assert.equal(event.replacedFonts.length, 2);
  assert.deepEqual(puts, [{ key: "brand/u-1/t-1/images/image-1.png", contentType: "image/png", bytes: PNG_BYTES.length }]);
  // learning stores the layouts as the style's `template`; the schema takes exactly what was read
  assert.ok(validators.style({ ...JSON.parse(JSON.stringify(styleOf(event))) }), JSON.stringify(validators.style.errors));
});

function styleOf(event: { layouts: unknown; mapping: unknown }) {
  const palette = Object.fromEntries(["bg", "ink", "muted", "brand", "deep", "soft", "accent", "accentInk", "surface", "line", "codeBg", "keyword", "string", "number"].map((k) => [k, "#336699"]));
  return { version: 1, family: "A", name: "x", palette, font: "noto-sans", corner: 1, backdrop: "none", layouts: { title: "split", bullets: "list", code: "wide", compare: "columns", takeaway: "card" }, template: { templateId: "t-1", aspect: 1.7778, layouts: event.layouts, mapping: event.mapping } };
}

test("each refusal is answered with its code and a message, and the contract accepts it", async () => {
  const cases: [string, Uint8Array, string][] = [
    ["ENCRYPTED", Buffer.concat([Buffer.from([0xd0, 0xcf, 0x11, 0xe0]), Buffer.alloc(100)]), "ENCRYPTED"],
    ["MACROS", await buildTemplate({ parts: { "ppt/vbaProject.bin": "x" } }), "MACROS"],
    ["INVALID_FILE", Buffer.from("plainly not a presentation, just text long enough"), "INVALID_FILE"],
    ["NO_MASTER", await editPackage(await buildTemplate(), (zip) => { for (const n of Object.keys(zip.files)) if (n.includes("slideMasters")) zip.remove(n); }), "NO_MASTER"],
  ];
  for (const [name, bytes, code] of cases) {
    const { store, puts } = fakeStore({ [request.sourceKey]: bytes });
    const result = await importTemplate(request, { store, log: () => {} });
    assert.deepEqual([result.type, (result.event as { code?: string }).code], ["failed", code], name);
    assert.ok(validators.templateFailed(result.event), JSON.stringify(validators.templateFailed.errors));
    assert.deepEqual(puts, [], "nothing is written for a refused template");
  }
});

test("a template that cannot be downloaded, or whose images cannot be written, is READ_FAILED", async () => {
  const missing = await importTemplate(request, { store: fakeStore({}).store, log: () => {} });
  assert.equal((missing.event as { code: string }).code, "READ_FAILED");
  const { store } = fakeStore({ [request.sourceKey]: await branded() });
  store.put = async () => { throw new Error("403"); };
  const unwritable = await importTemplate(request, { store, log: () => {} });
  assert.equal((unwritable.event as { code: string }).code, "READ_FAILED");
});

test("an import request is parsed from its known fields; a body with no template id is unreportable, a short one is answered", () => {
  assert.deepEqual(parseImportRequest(body({ extra: "x" })), request);
  assert.ok(validators.templateRequested(request), JSON.stringify(validators.templateRequested.errors));
  for (const bad of [Buffer.from("not json"), Buffer.from("[]"), body({ templateId: "" }), body({ templateId: "x".repeat(37) })]) assert.throws(() => parseImportRequest(bad), /templateId|body/);
  assert.throws(() => parseImportRequest(body({ sourceKey: "" })), /sourceKey is missing/);
});

function harness(over: Partial<ImportDeps> = {}) {
  const events: string[] = [];
  const published: TemplateImportResult[] = [];
  const io: DeliveryIo = { ack: () => events.push("ack"), nack: (requeue) => events.push(`nack:${requeue}`) };
  const deps: ImportDeps = {
    run: async (r) => ({ type: "failed", event: { templateId: r.templateId, code: "MACROS" } }),
    publish: async (r) => { events.push("published"); published.push(r); },
    log: () => {},
    sleep: async () => {},
    ...over,
  };
  return { events, published, io, deps };
}

test("the delivery is acked only after the result is published; an unconfirmed result requeues it; a body with no id goes to the dead-letter queue", async () => {
  const ok = harness();
  assert.equal(await processImportDelivery(body(), ok.io, ok.deps), "acked");
  assert.deepEqual(ok.events, ["published", "ack"]);

  const down = harness({ publish: async () => { throw new Error("channel closed"); } });
  assert.equal(await processImportDelivery(body(), down.io, down.deps), "requeued");
  assert.deepEqual(down.events, ["nack:true"]);

  const junk = harness();
  assert.equal(await processImportDelivery(Buffer.from("{}"), junk.io, junk.deps), "rejected");
  assert.deepEqual(junk.events, ["nack:false"]);

  const incomplete = harness();
  assert.equal(await processImportDelivery(body({ outputPrefix: "" }), incomplete.io, incomplete.deps), "acked");
  assert.deepEqual(incomplete.published.map((p) => [p.type, (p.event as { code?: string }).code]), [["failed", "READ_FAILED"]]);

  const crash = harness({ run: async () => { throw new Error("boom"); } });
  assert.equal(await processImportDelivery(body(), crash.io, crash.deps), "acked");
  assert.equal((crash.published[0].event as { code: string }).code, "READ_FAILED");
});

test("results go out on cinx.domain.events with the standard headers, and the queue is declared with its own dead-letter queue", async () => {
  const sent: { exchange: string; key: string; options: Record<string, any>; content: Buffer }[] = [];
  const channel = {
    on: () => undefined,
    publish: (exchange: string, key: string, content: Buffer, options: Record<string, any>, cb: (e: unknown) => void) => { sent.push({ exchange, key, content, options }); setImmediate(() => cb(null)); return true; },
  };
  const publisher = new ResultPublisher(channel as never, () => new Date("2026-11-29T01:02:03.000Z"));
  await publishImportResult(publisher, { type: "failed", event: { templateId: "t-1", code: "MACROS", message: "m" } });
  const [one] = sent;
  assert.deepEqual([one.exchange, one.key, one.options.persistent, one.options.mandatory], ["cinx.domain.events", "render.brand-template.import.failed", true, true]);
  assert.deepEqual({ ...one.options.headers, eventId: "x" }, { eventId: "x", eventType: "BrandTemplateImportFailed", eventVersion: 1, aggregateType: "BrandTemplate", aggregateId: "t-1", occurredAt: "2026-11-29T01:02:03.000Z" });
  assert.ok(validators.headers(one.options.headers));

  const calls: string[] = [];
  const record = (name: string) => async (...args: unknown[]) => { calls.push(`${name} ${args.map((a) => JSON.stringify(a)).join(" ")}`); };
  await declareTemplateQueue({ assertExchange: record("exchange"), assertQueue: record("queue"), bindQueue: record("bind") } as DeclareChannel);
  assert.ok(calls.includes('queue "render.template-import.queue" {"durable":true,"arguments":{"x-dead-letter-exchange":"dlx.exchange","x-dead-letter-routing-key":"render.template-import.dlq"}}'), calls.join("\n"));
  assert.ok(calls.includes('bind "render.template-import.queue" "learning.events.exchange" "learning.brand-template.import.requested"'));
  assert.ok(calls.includes('bind "render.template-import.dlq" "dlx.exchange" "render.template-import.dlq"'));
  assert.equal(TEMPLATE_TOPOLOGY.completedKey, "render.brand-template.import.completed");
});
