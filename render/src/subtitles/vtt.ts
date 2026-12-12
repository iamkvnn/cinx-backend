/** One subtitle cue: a sentence and where it was measured to start and end in the finished video. */
export interface Cue {
  start: number;
  end: number;
  text: string;
}

/** `HH:MM:SS.mmm` */
export function timestamp(seconds: number): string {
  const ms = Math.round(Math.max(0, seconds) * 1000);
  const pad = (n: number, width = 2) => String(n).padStart(width, "0");
  return `${pad(Math.floor(ms / 3_600_000))}:${pad(Math.floor(ms / 60_000) % 60)}:${pad(Math.floor(ms / 1000) % 60)}.${pad(ms % 1000, 3)}`;
}

const escapeCue = (text: string) => text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/\s*\n\s*/g, " ").trim();

/**
 * WebVTT from the narration's own sentences and the lengths of their audio (BR-AIC-17): no speech recognition. A cue is never
 * empty and never ends before it starts.
 */
export function toWebVtt(cues: Cue[]): string {
  const body = cues
    .filter((c) => escapeCue(c.text))
    .map((c, i) => `${i + 1}\n${timestamp(c.start)} --> ${timestamp(Math.max(c.end, c.start + 0.001))}\n${escapeCue(c.text)}`);
  return `WEBVTT\n\n${body.join("\n\n")}${body.length ? "\n" : ""}`;
}
