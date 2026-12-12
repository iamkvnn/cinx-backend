import assert from "node:assert/strict";
import { test } from "node:test";
import { runBuild } from "../src/build.ts";
import { fetchRendererVersion } from "../src/version.ts";
import { baseRequest, contractValidators, fakeDeps } from "./fixtures.ts";

const validators = contractValidators();

test("a READING_PDF build uploads the PDF to the requested key and completes with its file", async () => {
  const { deps, uploads, rendered } = fakeDeps();
  const result = await runBuild(baseRequest, deps);
  assert.deepEqual(uploads, [{ key: "ai-builds/b-1/lesson.pdf", bytes: 1234, contentType: "application/pdf" }]);
  assert.deepEqual(rendered, [{ lessonTitle: "Indexes in MySQL", language: "en", scenes: baseRequest.scenes }], "the page gets the title, language and scenes, nothing else");
  assert.equal(result.type, "completed");
  assert.deepEqual(result.event, {
    buildId: "b-1",
    files: [{ role: "pdf", key: "ai-builds/b-1/lesson.pdf", contentType: "application/pdf", bytes: 1234 }],
    pages: 3,
    rendererVersion: "web-1.4.0",
  });
  assert.ok(validators.completed(result.event), JSON.stringify(validators.completed.errors));
});

test("a page that never becomes ready is RENDER_FAILED and nothing is uploaded", async () => {
  const { deps, uploads } = fakeDeps({
    renderer: { render: async () => { throw new Error("the print page was not ready within 60000 ms"); } },
  });
  const result = await runBuild(baseRequest, deps);
  assert.equal(result.type, "failed");
  assert.deepEqual(result.event, { buildId: "b-1", code: "RENDER_FAILED", message: "the print page was not ready within 60000 ms" });
  assert.deepEqual(uploads, []);
  assert.ok(validators.failed(result.event), JSON.stringify(validators.failed.errors));
});

test("an upload that fails is UPLOAD_FAILED, with a message inside the contract's 500 characters", async () => {
  const { deps } = fakeDeps({ store: { put: async () => { throw new Error("x".repeat(900)); }, putFile: async () => 0, get: async () => new Uint8Array() } });
  const result = await runBuild(baseRequest, deps);
  assert.equal(result.type, "failed");
  assert.equal(result.event.code, "UPLOAD_FAILED");
  assert.equal((result.event as { message: string }).message.length, 500);
  assert.ok(validators.failed(result.event), JSON.stringify(validators.failed.errors));
});

test("the page count is left out when it cannot be read", async () => {
  const { deps } = fakeDeps({ renderer: { render: async () => ({ pdf: new Uint8Array(10), pages: 0 }) } });
  const result = await runBuild(baseRequest, deps);
  assert.equal("pages" in result.event, false);
  assert.ok(validators.completed(result.event), JSON.stringify(validators.completed.errors));
});

test("the renderer version comes from version.json, and is unknown when it is absent or odd", async () => {
  const answer = (status: number, body: unknown) => (async () => new Response(JSON.stringify(body), { status })) as unknown as typeof fetch;
  assert.equal(await fetchRendererVersion("http://b", answer(200, { version: "2026.11.24-abc" })), "2026.11.24-abc");
  assert.equal(await fetchRendererVersion("http://b", answer(404, {})), "unknown");
  assert.equal(await fetchRendererVersion("http://b", answer(200, { version: 7 })), "unknown");
  assert.equal(await fetchRendererVersion("http://b", (async () => { throw new Error("refused"); }) as unknown as typeof fetch), "unknown");
});
