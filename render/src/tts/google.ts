import { createSign } from "node:crypto";
import { readFile } from "node:fs/promises";
import type { Voice } from "./voices.js";

/**
 * Google Cloud Text-to-Speech over its REST API (`text:synthesize`), asking for LINEAR16 so the answer is a WAV like Piper's.
 * Not exercised against the real service yet: the tests use a fake `fetch`.
 */
export interface GoogleCredentials {
  apiKey: string;
  /** Path to a service-account JSON file; used when there is no API key. */
  credentialsFile: string;
}

const ENDPOINT = "https://texttospeech.googleapis.com/v1/text:synthesize";
const TOKEN_URL = "https://oauth2.googleapis.com/token";
const SCOPE = "https://www.googleapis.com/auth/cloud-platform";
const SAMPLE_RATE = 22_050;

const b64url = (b: Buffer | string) => Buffer.from(b).toString("base64url");

export class GoogleTts {
  private token: { value: string; expiresAt: number } | null = null;

  constructor(private readonly creds: GoogleCredentials, private readonly fetchFn: typeof fetch = fetch, private readonly now: () => number = Date.now) {}

  /** The WAV bytes for one sentence. */
  async synthesize(text: string, voice: Voice): Promise<Buffer> {
    const res = await this.fetchFn(ENDPOINT, {
      method: "POST",
      headers: { "content-type": "application/json", ...(await this.authHeader()) },
      body: JSON.stringify({
        input: { text },
        voice: { languageCode: voice.languageCode, name: voice.googleName },
        audioConfig: { audioEncoding: "LINEAR16", sampleRateHertz: SAMPLE_RATE },
      }),
      signal: AbortSignal.timeout(30_000),
    });
    if (!res.ok) throw new Error(`Google TTS answered ${res.status}: ${(await res.text().catch(() => "")).slice(0, 200)}`);
    const body = (await res.json()) as { audioContent?: unknown };
    if (typeof body.audioContent !== "string" || !body.audioContent) throw new Error("Google TTS returned no audio");
    return Buffer.from(body.audioContent, "base64");
  }

  private async authHeader(): Promise<Record<string, string>> {
    if (this.creds.apiKey) return { "x-goog-api-key": this.creds.apiKey };
    return { authorization: `Bearer ${await this.accessToken()}` };
  }

  /** Service-account flow: a self-signed RS256 JWT exchanged for a short-lived access token. */
  private async accessToken(): Promise<string> {
    if (this.token && this.token.expiresAt > this.now() + 60_000) return this.token.value;
    const key = JSON.parse(await readFile(this.creds.credentialsFile, "utf8")) as { client_email?: string; private_key?: string };
    if (!key.client_email || !key.private_key) throw new Error("GOOGLE_TTS_CREDENTIALS is not a service-account file");
    const iat = Math.floor(this.now() / 1000);
    const unsigned = `${b64url(JSON.stringify({ alg: "RS256", typ: "JWT" }))}.${b64url(JSON.stringify({ iss: key.client_email, scope: SCOPE, aud: TOKEN_URL, iat, exp: iat + 3600 }))}`;
    const jwt = `${unsigned}.${b64url(createSign("RSA-SHA256").update(unsigned).sign(key.private_key))}`;
    const res = await this.fetchFn(TOKEN_URL, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: jwt }),
      signal: AbortSignal.timeout(15_000),
    });
    if (!res.ok) throw new Error(`Google token endpoint answered ${res.status}`);
    const body = (await res.json()) as { access_token?: string; expires_in?: number };
    if (!body.access_token) throw new Error("Google token endpoint returned no token");
    this.token = { value: body.access_token, expiresAt: this.now() + (body.expires_in ?? 3600) * 1000 };
    return body.access_token;
  }
}
