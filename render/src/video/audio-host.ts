import { createReadStream } from "node:fs";
import type { IncomingMessage, ServerResponse } from "node:http";

/** A file a build serves to its own Chrome: where it is on disk and what to call it. */
export interface HostedAsset {
  path: string;
  contentType: string;
}

/**
 * Serves a running build's narration and style images to the Chrome that Remotion (or the print page) drives, from the worker's
 * own HTTP server. Everything is a lookup key registered for a build that is still running, never a path.
 */
export interface AssetHost {
  /** Starts serving `files` (scene id to WAV path) under the build's id; the returned function stops it. */
  register(buildId: string, files: Map<string, string>): () => void;
  urlFor(buildId: string, sceneId: string): string;
  /** Starts serving style images (asset name to file) under the build's id; the returned function stops it. */
  registerAssets(buildId: string, assets: Map<string, HostedAsset>): () => void;
  assetUrl(buildId: string, name: string): string;
}

/** Kept for the narration's callers. */
export type AudioHost = AssetHost;

const PREFIX = "/audio/";
const ASSET_PREFIX = "/asset/";

/**
 * `GET /audio/<buildId>/<sceneId>.wav` and `GET /asset/<buildId>/<name>`. Only files registered for a build that is still running
 * can be read, and the path is only ever a lookup key, never joined into a file path, so no request reaches any other file.
 */
export class HttpAssetHost implements AssetHost {
  private readonly builds = new Map<string, Map<string, string>>();
  private readonly assets = new Map<string, Map<string, HostedAsset>>();

  constructor(private readonly baseUrl: string) {}

  register(buildId: string, files: Map<string, string>): () => void {
    this.builds.set(buildId, files);
    return () => {
      this.builds.delete(buildId);
    };
  }

  urlFor(buildId: string, sceneId: string): string {
    return `${this.baseUrl}${PREFIX}${encodeURIComponent(buildId)}/${encodeURIComponent(sceneId)}.wav`;
  }

  registerAssets(buildId: string, assets: Map<string, HostedAsset>): () => void {
    this.assets.set(buildId, assets);
    return () => {
      this.assets.delete(buildId);
    };
  }

  assetUrl(buildId: string, name: string): string {
    return `${this.baseUrl}${ASSET_PREFIX}${encodeURIComponent(buildId)}/${encodeURIComponent(name)}`;
  }

  /** Answers the request and returns true when it was an audio or asset path; false leaves it to the caller. */
  handle(req: IncomingMessage, res: ServerResponse): boolean {
    const url = req.url ?? "";
    const audio = url.startsWith(PREFIX);
    if (!audio && !url.startsWith(ASSET_PREFIX)) return false;
    if (req.method !== "GET" && req.method !== "HEAD") {
      res.writeHead(405, { allow: "GET, HEAD" }).end();
      return true;
    }
    const rest = url.slice((audio ? PREFIX : ASSET_PREFIX).length).split("?")[0];
    const found = audio ? this.lookup(rest) : this.lookupAsset(rest);
    if (!found) {
      res.writeHead(404).end();
      return true;
    }
    const path = typeof found === "string" ? found : found.path;
    const contentType = typeof found === "string" ? "audio/wav" : found.contentType;
    const stream = createReadStream(path);
    stream.once("error", () => {
      if (!res.headersSent) res.writeHead(404);
      res.end();
    });
    stream.once("open", () => {
      res.writeHead(200, { "content-type": contentType, "cache-control": "no-store", "access-control-allow-origin": "*" });
      if (req.method === "HEAD") {
        stream.destroy();
        res.end();
      } else stream.pipe(res);
    });
    return true;
  }

  private lookupAsset(rest: string): HostedAsset | null {
    const parts = rest.split("/");
    if (parts.length !== 2) return null;
    try {
      return this.assets.get(decodeURIComponent(parts[0]))?.get(decodeURIComponent(parts[1])) ?? null;
    } catch {
      return null;
    }
  }

  private lookup(rest: string): string | null {
    const parts = rest.split("/");
    if (parts.length !== 2 || !parts[1].endsWith(".wav")) return null;
    try {
      const buildId = decodeURIComponent(parts[0]);
      const sceneId = decodeURIComponent(parts[1].slice(0, -".wav".length));
      return this.builds.get(buildId)?.get(sceneId) ?? null;
    } catch {
      return null;
    }
  }
}

/** The narration host under its first name. */
export const HttpAudioHost = HttpAssetHost;
