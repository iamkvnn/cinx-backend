import { createServiceToken } from "@cinx/service-token";
import { config } from "./config.js";
import type { Bundle } from "./types.js";

/** Calls to learning's `/internal/**` with a client-credentials token from the auth service, as campus does (`campus/src/internal.ts`). */

const serviceToken = createServiceToken({
  tokenUri: config.auth.tokenUri,
  clientId: config.auth.clientId,
  clientSecret: config.auth.clientSecret,
  audience: "cinx-learning-internal",
});

/** A failure the caller should not retry: the release does not exist, or the runner may not read it. */
export class BundleRejected extends Error {}

export interface BundleFetchOptions {
  fetchImpl?: typeof fetch;
  token?: () => Promise<string>;
  sleep?: (ms: number) => Promise<void>;
  baseUrl?: string;
}

const RETRY_DELAYS_MS = [500, 1500];
const cache = new Map<string, Bundle>();
const CACHE_MAX = 100;

const inflight = new Map<string, Promise<Bundle>>();

export function clearBundleCache() {
  cache.clear();
  inflight.clear();
}

/**
 * The release's bundle, cached by content hash (a bundle never changes under one hash). Network errors and 5xx are
 * retried twice; 401 drops the cached token once; any other 4xx is final.
 */
export async function fetchBundle(releaseId: string, contentHash: string, opts: BundleFetchOptions = {}): Promise<Bundle> {
  const hit = cache.get(contentHash);
  if (hit) return hit;
  // jobs that arrive together for one release share a single fetch
  const pending = inflight.get(contentHash);
  if (pending) return pending;
  const fetching = download(releaseId, contentHash, opts).finally(() => inflight.delete(contentHash));
  inflight.set(contentHash, fetching);
  return fetching;
}

async function download(releaseId: string, contentHash: string, opts: BundleFetchOptions): Promise<Bundle> {  const doFetch = opts.fetchImpl ?? fetch;
  const sleep = opts.sleep ?? ((ms: number) => new Promise<void>((r) => setTimeout(r, ms)));
  const url = `${opts.baseUrl ?? config.learningBaseUrl}/internal/labs/releases/${encodeURIComponent(releaseId)}/bundle`;
  let lastError: unknown;
  for (let attempt = 0; attempt <= RETRY_DELAYS_MS.length; attempt++) {
    if (attempt > 0) await sleep(RETRY_DELAYS_MS[attempt - 1]);
    try {
      const token = await (opts.token ?? serviceToken.get)();
      const res = await doFetch(url, { headers: { authorization: `Bearer ${token}` }, signal: AbortSignal.timeout(10_000) });
      if (res.status === 401) serviceToken.drop();
      if (res.ok) {
        const data = ((await res.json()) as { data?: Bundle }).data;
        if (!data) throw new BundleRejected("bundle response has no data");
        if (data.contentHash !== contentHash) throw new BundleRejected(`release ${releaseId} has content hash ${data.contentHash}, the job asked for ${contentHash}`);
        if (cache.size >= CACHE_MAX) cache.delete(cache.keys().next().value!);
        cache.set(contentHash, data);
        return data;
      }
      if (res.status >= 400 && res.status < 500 && res.status !== 401 && res.status !== 408 && res.status !== 429) {
        throw new BundleRejected(`GET bundle of ${releaseId} failed: ${res.status}`);
      }
      lastError = new Error(`GET bundle of ${releaseId} failed: ${res.status}`);
    } catch (err) {
      if (err instanceof BundleRejected) throw err;
      lastError = err;
    }
  }
  throw lastError instanceof Error ? lastError : new Error(String(lastError));
}
