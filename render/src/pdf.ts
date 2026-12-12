import puppeteer, { type Browser, type Page } from "puppeteer-core";
import type { Config } from "./config.js";
import type { PrintPayload } from "./types.js";

/** Prints the lesson to one PDF; a fake stands in for it in the handler's tests. */
export interface PdfRenderer {
  render(payload: PrintPayload): Promise<{ pdf: Uint8Array; pages: number }>;
}

export interface ChromeOptions {
  bundleUrl: string;
  readyTimeoutMs: number;
  pdfTimeoutMs: number;
  browser: Config["browser"];
  /** The browser binary; resolved once, on the first job. */
  executable: () => Promise<string>;
  log?: (message: string) => void;
}

/** Skia writes each page as a `/Type /Page` dictionary and the page tree as `/Type /Pages`. */
export function countPages(pdf: Uint8Array): number {
  return (Buffer.from(pdf).toString("latin1").match(/\/Type\s*\/Page(?![A-Za-z])/g) ?? []).length;
}

/**
 * Opens `<bundleUrl>/print.html` in headless Chromium, hands it the lesson before any page script runs, waits for the page to
 * say it is drawn, and prints. Only the bundle's origin (and `allowedOrigins`) can be loaded: the worker renders nothing else.
 */
export class ChromePdfRenderer implements PdfRenderer {
  private executable: Promise<string> | null = null;

  constructor(private readonly opts: ChromeOptions) {}

  async render(payload: PrintPayload): Promise<{ pdf: Uint8Array; pages: number }> {
    const { bundleUrl, readyTimeoutMs, pdfTimeoutMs, browser: settings } = this.opts;
    this.executable ??= this.opts.executable();
    const browser: Browser = await puppeteer.launch({
      executablePath: await this.executable,
      headless: "shell",
      args: ["--disable-gpu", "--disable-dev-shm-usage", ...(settings.noSandbox ? ["--no-sandbox"] : [])],
    });
    try {
      const page = await browser.newPage();
      const problems = await this.guard(page, bundleUrl, settings.allowedOrigins);
      // data, not code: the page reads it as a plain object
      await page.evaluateOnNewDocument((lesson) => {
        (globalThis as unknown as { __CINX_LESSON__: unknown }).__CINX_LESSON__ = lesson;
      }, payload as unknown as Record<string, unknown>);

      const response = await page.goto(`${bundleUrl}/print.html`, { waitUntil: "load", timeout: readyTimeoutMs });
      if (!response || !response.ok()) throw new Error(`print.html answered ${response?.status() ?? "nothing"}`);
      try {
        await page.waitForFunction('document.body && document.body.dataset.ready === "true"', { timeout: readyTimeoutMs });
      } catch {
        const last = problems.pageErrors.at(-1);
        throw new Error(`the print page was not ready within ${readyTimeoutMs} ms${last ? ` (page error: ${last})` : ""}`);
      }
      if (problems.blocked.size) this.opts.log?.(`blocked ${problems.blocked.size} request(s) outside the bundle: ${[...problems.blocked].slice(0, 3).join(", ")}`);
      // slides: one 16:9 landscape page per scene (the page's own @page size wins); the reading PDF stays A4
      const pdf = await page.pdf(
        payload.mode === "slides"
          ? { width: "13.333in", height: "7.5in", printBackground: true, preferCSSPageSize: true, timeout: pdfTimeoutMs }
          : { format: "A4", printBackground: true, timeout: pdfTimeoutMs },
      );
      return { pdf, pages: countPages(pdf) };
    } finally {
      await browser.close().catch(() => undefined);
    }
  }

  /** Aborts every request whose origin is not allowed, and remembers what was blocked and what the page threw. */
  private async guard(page: Page, bundleUrl: string, extraOrigins: string[]) {
    const allowed = new Set([new URL(bundleUrl).origin, ...extraOrigins]);
    const problems = { blocked: new Set<string>(), pageErrors: [] as string[] };
    await page.setRequestInterception(true);
    page.on("request", (req) => {
      const url = req.url();
      const local = url.startsWith("data:") || url.startsWith("blob:") || url.startsWith("about:");
      if (local || allowed.has(new URL(url).origin)) void req.continue();
      else {
        problems.blocked.add(new URL(url).origin);
        void req.abort("blockedbyclient");
      }
    });
    page.on("pageerror", (err) => problems.pageErrors.push(String((err as Error)?.message ?? err).slice(0, 200)));
    return problems;
  }
}
