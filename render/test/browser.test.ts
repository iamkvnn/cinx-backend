import assert from "node:assert/strict";
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { after, before, test } from "node:test";
import { resolveBrowserExecutable } from "../src/browser.ts";
import { runBuild } from "../src/build.ts";
import { ChromePdfRenderer, countPages } from "../src/pdf.ts";
import type { ObjectStore } from "../src/store.ts";
import { fetchRendererVersion } from "../src/version.ts";
import { baseRequest, fakeDeps, scene } from "./fixtures.ts";

/**
 * Real headless Chromium against a local stand-in for cinx-web's print page. Opt-in because the first run downloads Chrome
 * Headless Shell (about 140 MB): RENDER_BROWSER_TESTS=1 pnpm test:browser
 */
const enabled = process.env.RENDER_BROWSER_TESTS === "1";
const options = { skip: !enabled && "set RENDER_BROWSER_TESTS=1 (downloads Chrome Headless Shell on the first run)" };

// reads what the worker injected, draws one section per scene, and only then says it is ready
const PRINT_PAGE = `<!doctype html><html><head><meta charset="utf-8"><style>section{height:200px;background:#eef}section+section{page-break-before:always}</style></head><body>
<script>
  const lesson = window.__CINX_LESSON__;
  for (const s of lesson.scenes) {
    const el = document.createElement("section");
    el.textContent = lesson.lessonTitle + " / " + s.heading;
    document.body.append(el);
  }
  window.__seenByPage = lesson.scenes.length;
  setTimeout(() => { document.body.dataset.ready = "true"; }, 150);
</script>
<img src="OUTSIDE/tracker.png"></body></html>`;
const STUCK_PAGE = `<!doctype html><html><body><p>drawing…</p></body></html>`;

let bundle: Server;
let outside: Server;
let bundleUrl: string;
const outsideHits: string[] = [];
const listen = (server: Server) => new Promise<number>((r) => server.listen(0, "127.0.0.1", () => r((server.address() as AddressInfo).port)));

before(async () => {
  if (!enabled) return;
  outside = createServer((req, res) => { outsideHits.push(req.url ?? ""); res.writeHead(200).end(); });
  const outsidePort = await listen(outside);
  bundle = createServer((req: IncomingMessage, res: ServerResponse) => {
    const html = (body: string) => res.writeHead(200, { "content-type": "text/html" }).end(body);
    if (req.url === "/ok/print.html") return html(PRINT_PAGE.replace("OUTSIDE", `http://127.0.0.1:${outsidePort}`));
    if (req.url === "/stuck/print.html") return html(STUCK_PAGE);
    if (req.url === "/ok/version.json") return res.writeHead(200, { "content-type": "application/json" }).end('{"version":"fixture-7"}');
    res.writeHead(404).end();
  });
  bundleUrl = `http://127.0.0.1:${await listen(bundle)}`;
});
after(() => { bundle?.close(); outside?.close(); });

const renderer = (path: string, readyTimeoutMs = 20_000) =>
  new ChromePdfRenderer({
    bundleUrl: `${bundleUrl}${path}`,
    readyTimeoutMs,
    pdfTimeoutMs: 30_000,
    browser: { executable: "", noSandbox: false, allowedOrigins: [] },
    executable: () => resolveBrowserExecutable({ executable: "", noSandbox: false, allowedOrigins: [] }),
  });

test("the scenes are drawn by the page and printed to a PDF, one page per scene, and nothing outside the bundle is loaded", options, async () => {
  const { pdf, pages } = await renderer("/ok").render({ lessonTitle: "Indexes", language: "en", scenes: [scene(), scene({ id: "s2" }), scene({ id: "s3" })] });
  assert.equal(Buffer.from(pdf).subarray(0, 5).toString(), "%PDF-");
  assert.equal(pages, 3);
  assert.equal(countPages(pdf), 3);
  assert.deepEqual(outsideHits, [], "a request to another origin is blocked");
});

test("a page that never says it is ready fails instead of printing a blank PDF", options, async () => {
  await assert.rejects(renderer("/stuck", 1_500).render({ lessonTitle: "x", language: "en", scenes: [scene()] }), /not ready within 1500 ms/);
});

test("a build against the fixture uploads the PDF and completes, reading the bundle's version", options, async () => {
  const uploads: { key: string; bytes: number }[] = [];
  const store: ObjectStore = { put: async (key, body) => { uploads.push({ key, bytes: body.byteLength }); }, putFile: async () => 0, get: async () => new Uint8Array() };
  const result = await runBuild(baseRequest, {
    ...fakeDeps().deps,
    renderer: renderer("/ok"),
    store,
    rendererVersion: () => fetchRendererVersion(`${bundleUrl}/ok`),
  });
  assert.equal(result.type, "completed");
  assert.equal(result.event.rendererVersion, "fixture-7");
  assert.equal((result.event as { pages?: number }).pages, 2);
  assert.equal(uploads[0].key, "ai-builds/b-1/lesson.pdf");
  assert.equal(uploads[0].bytes, (result.event as { files: { bytes: number }[] }).files[0].bytes);
});

test("a missing print.html is RENDER_FAILED with the status", options, async () => {
  const result = await runBuild(baseRequest, { ...fakeDeps().deps, renderer: renderer("/missing"), rendererVersion: async () => "unknown" });
  assert.equal(result.type, "failed");
  assert.match((result.event as { message: string }).message, /print\.html answered 404/);
});
