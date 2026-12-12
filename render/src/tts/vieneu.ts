import { parseWav } from "./wav.js";

export interface VieneuSettings {
  url: string;
  apiKey?: string;
  /** One speech request. */
  timeoutMs?: number;
}

/** Why a VieNeu call failed. `unreachable` is the server being down or not answering; `rejected` is an answer that says no. */
export class VieneuError extends Error {
  constructor(message: string, readonly kind: "unreachable" | "rejected") {
    super(message);
  }
}

const MODEL = "vieneu-v3-turbo";
const MAX_ATTEMPTS = 4;

/**
 * VieNeu-TTS v3 Turbo's OpenAI-compatible server (`apps/openai_speech.py`). Speech is `POST /v1/audio/speech` answered with a
 * WAV (48 kHz, 16-bit, mono; its header announces an unknown length, which `parseWav` copes with); voices are listed with
 * `GET /v1/voices` and an own voice is enrolled with `POST /v1/voices`, kept in the server's memory only.
 */
export class VieneuClient {
  constructor(
    private readonly settings: VieneuSettings,
    private readonly fetchFn: typeof fetch = fetch,
    private readonly sleep: (ms: number) => Promise<void> = (ms) => new Promise((r) => setTimeout(r, ms)),
  ) {}

  private headers(extra: Record<string, string> = {}): Record<string, string> {
    return { ...extra, ...(this.settings.apiKey ? { authorization: `Bearer ${this.settings.apiKey}` } : {}) };
  }

  private async call(path: string, init: RequestInit, timeoutMs: number): Promise<Response> {
    try {
      return await this.fetchFn(`${this.settings.url}${path}`, { ...init, signal: AbortSignal.timeout(timeoutMs) });
    } catch (err) {
      const cause = (err as { cause?: { code?: string } })?.cause?.code ?? (err as Error)?.name ?? "error";
      throw new VieneuError(`the VieNeu server did not answer (${cause})`, "unreachable");
    }
  }

  private async refusal(what: string, res: Response): Promise<VieneuError> {
    let detail = "";
    try {
      const body = (await res.json()) as { error?: { message?: unknown } };
      if (typeof body?.error?.message === "string") detail = `: ${body.error.message}`;
    } catch {
      // no JSON body
    }
    // a gateway in front of the server that is down answers 502-504: the same as no answer
    return new VieneuError(`VieNeu ${what} answered ${res.status}${detail}`.slice(0, 300), res.status >= 502 && res.status <= 504 ? "unreachable" : "rejected");
  }

  /** The names the server answers to: each voice's id plus its aliases ("Minh Quân" is an alias of the preset "Hải Đăng"). Doubles as the reachability check. */
  async voices(): Promise<string[]> {
    const res = await this.call("/v1/voices", { headers: this.headers() }, Math.max(2_000, (this.settings.timeoutMs ?? 120_000) / 10));
    if (!res.ok) throw await this.refusal("voice list", res);
    const body = (await res.json()) as { data?: { id?: unknown; aliases?: unknown }[] };
    return (body.data ?? []).flatMap((v) => [v.id, ...(Array.isArray(v.aliases) ? v.aliases : [])]).filter((n): n is string => typeof n === "string");
  }

  /**
   * Enrols a 3-8 s clip as `name` (multipart `name`, `file`, `denoise`). A name that already holds an enrolled voice is silently
   * replaced; the name of a built-in voice is refused with 409. Nothing is stored on disk by the server.
   */
  async enrol(name: string, wav: Uint8Array): Promise<void> {
    const form = new FormData();
    form.set("name", name);
    form.set("denoise", "true");
    form.set("file", new Blob([new Uint8Array(wav)], { type: "audio/wav" }), "sample.wav");
    const res = await this.call("/v1/voices", { method: "POST", headers: this.headers(), body: form }, this.settings.timeoutMs ?? 120_000);
    if (!res.ok) throw await this.refusal("voice enrolment", res);
  }

  /** The WAV for `text` in the voice named `voice` (a preset name or an enrolled one). A busy server (429) is retried after its Retry-After. */
  async speak(text: string, voice: string): Promise<Buffer> {
    const body = JSON.stringify({ model: MODEL, voice, input: text, response_format: "wav" });
    for (let attempt = 1; ; attempt++) {
      const res = await this.call("/v1/audio/speech", { method: "POST", headers: this.headers({ "content-type": "application/json" }), body }, this.settings.timeoutMs ?? 120_000);
      if (res.status === 429 && attempt < MAX_ATTEMPTS) {
        const wait = Number(res.headers.get("retry-after"));
        await res.arrayBuffer().catch(() => undefined);
        await this.sleep(Math.min(Math.max(Number.isFinite(wait) && wait > 0 ? wait : 2, 1), 10) * 1000);
        continue;
      }
      if (!res.ok) throw await this.refusal("speech", res);
      let audio: Buffer;
      try {
        audio = Buffer.from(await res.arrayBuffer());
      } catch {
        throw new VieneuError("the VieNeu server dropped the audio half way", "unreachable");
      }
      if (parseWav(audio).data.length === 0) throw new VieneuError("VieNeu returned no audio", "rejected");
      return audio;
    }
  }
}
