/** Just enough RIFF/WAVE for 16-bit PCM: read what a TTS engine wrote, join sentences with a pause, write the scene's file. */
export interface WavFormat {
  sampleRate: number;
  channels: number;
  bitsPerSample: number;
}

export interface Wav extends WavFormat {
  data: Buffer;
}

export function parseWav(buf: Buffer): Wav {
  if (buf.length < 12 || buf.toString("latin1", 0, 4) !== "RIFF" || buf.toString("latin1", 8, 12) !== "WAVE") throw new Error("not a WAV file");
  let format: WavFormat | null = null;
  let offset = 12;
  while (offset + 8 <= buf.length) {
    const id = buf.toString("latin1", offset, offset + 4);
    const size = buf.readUInt32LE(offset + 4);
    const body = offset + 8;
    if (id === "fmt ") {
      if (buf.readUInt16LE(body) !== 1) throw new Error("only PCM WAV is supported");
      format = { channels: buf.readUInt16LE(body + 2), sampleRate: buf.readUInt32LE(body + 4), bitsPerSample: buf.readUInt16LE(body + 14) };
    } else if (id === "data") {
      if (!format) throw new Error("WAV data before its fmt chunk");
      // a streamed WAV may announce 0xFFFFFFFF; never read past the buffer
      return { ...format, data: buf.subarray(body, Math.min(body + size, buf.length)) };
    }
    offset = body + size + (size % 2);
  }
  throw new Error("WAV has no data chunk");
}

export function makeWav(wav: Wav): Buffer {
  const { sampleRate, channels, bitsPerSample, data } = wav;
  const blockAlign = (channels * bitsPerSample) / 8;
  const head = Buffer.alloc(44);
  head.write("RIFF", 0, "latin1");
  head.writeUInt32LE(36 + data.length, 4);
  head.write("WAVEfmt ", 8, "latin1");
  head.writeUInt32LE(16, 16);
  head.writeUInt16LE(1, 20);
  head.writeUInt16LE(channels, 22);
  head.writeUInt32LE(sampleRate, 24);
  head.writeUInt32LE(sampleRate * blockAlign, 28);
  head.writeUInt16LE(blockAlign, 32);
  head.writeUInt16LE(bitsPerSample, 34);
  head.write("data", 36, "latin1");
  head.writeUInt32LE(data.length, 40);
  return Buffer.concat([head, data]);
}

export const wavSeconds = (wav: Wav) => wav.data.length / ((wav.sampleRate * wav.channels * wav.bitsPerSample) / 8);

export function silentWav(format: WavFormat, seconds: number): Wav {
  const blockAlign = (format.channels * format.bitsPerSample) / 8;
  return { ...format, data: Buffer.alloc(Math.round(seconds * format.sampleRate) * blockAlign) };
}

/** The parts one after another, `gapSeconds` of silence between them. All parts must share one format (one engine, one voice). */
export function concatWav(parts: Wav[], gapSeconds = 0): Wav {
  if (parts.length === 0) throw new Error("nothing to concatenate");
  const [first] = parts;
  for (const p of parts) {
    if (p.sampleRate !== first.sampleRate || p.channels !== first.channels || p.bitsPerSample !== first.bitsPerSample) throw new Error("WAV parts differ in format");
  }
  const gap = gapSeconds > 0 ? silentWav(first, gapSeconds).data : Buffer.alloc(0);
  const chunks: Buffer[] = [];
  parts.forEach((p, i) => {
    if (i > 0 && gap.length) chunks.push(gap);
    chunks.push(p.data);
  });
  return { sampleRate: first.sampleRate, channels: first.channels, bitsPerSample: first.bitsPerSample, data: Buffer.concat(chunks) };
}
