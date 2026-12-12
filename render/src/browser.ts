import type { Config } from "./config.js";

/** The Chrome Headless Shell binary: the configured path, else the one @remotion/renderer downloads (and phase 2 renders with). */
export async function resolveBrowserExecutable(settings: Config["browser"]): Promise<string> {
  if (settings.executable) return settings.executable;
  const { ensureBrowser } = await import("@remotion/renderer");
  const status = await ensureBrowser({ logLevel: "warn" });
  if (status.type === "user-defined-path" || status.type === "local-puppeteer-browser") return status.path;
  throw new Error(`no usable browser (${status.type}); run \`pnpm browser\` or set RENDER_BROWSER_EXECUTABLE`);
}
