/** The scene bundle's version from `<bundleUrl>/version.json` (`{version}`), or "unknown"; a build records it (version skew). */
export async function fetchRendererVersion(bundleUrl: string, fetchFn: typeof fetch = fetch): Promise<string> {
  try {
    const res = await fetchFn(`${bundleUrl}/version.json`, { signal: AbortSignal.timeout(5_000) });
    if (!res.ok) return "unknown";
    const body = (await res.json()) as { version?: unknown };
    return typeof body.version === "string" && body.version.length > 0 ? body.version.slice(0, 100) : "unknown";
  } catch {
    return "unknown";
  }
}
