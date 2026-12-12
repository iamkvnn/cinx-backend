// The client-credentials token a CINX service calls other services' /internal/** APIs with, as
// CinxServiceTokenRequestInterceptor does in Java. Plain JavaScript on purpose: nothing to build.

/**
 * @param {{ tokenUri: string, clientId: string, clientSecret: string, audience: string, fetchImpl?: typeof fetch, now?: () => number }} options
 */
export function createServiceToken(options) {
  // the global is looked up at call time, so a test that replaces it is honoured
  const doFetch = options.fetchImpl ?? ((input, init) => fetch(input, init));
  const now = options.now ?? Date.now;
  let cached = null;
  let pending = null;

  async function request() {
    const body = new URLSearchParams({
      grant_type: "client_credentials",
      client_id: options.clientId,
      client_secret: options.clientSecret,
      // auth issues one token per target service and refuses a request without it
      audience: options.audience,
    });
    const res = await doFetch(options.tokenUri, { method: "POST", body, signal: AbortSignal.timeout(5000) });
    if (!res.ok) throw new Error(`service token request failed: ${res.status}`);
    const json = await res.json();
    // renew a little early so a call never leaves with a token about to expire
    cached = { token: json.access_token, until: now() + Math.max(10, json.expires_in - 30) * 1000 };
    return cached.token;
  }

  return {
    /** The cached token, or a fresh one; callers that arrive while it is being fetched share that one request. */
    get() {
      if (cached && cached.until > now()) return Promise.resolve(cached.token);
      pending ??= request().finally(() => {
        pending = null;
      });
      return pending;
    },
    /** Forget the token, after a 401 said it is no longer good. */
    drop() {
      cached = null;
    },
  };
}
