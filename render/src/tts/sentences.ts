/**
 * Splits narration into the sentences that are spoken one by one, and that become the subtitle cues.
 * ICU's sentence rules keep "3.5" and "O(log n)." whole; a piece with no letter or digit ("...") joins the sentence before it.
 */
export function splitSentences(narration: string, language: string): string[] {
  const text = narration.replace(/\s+/g, " ").trim();
  if (!text) return [];
  const segmenter = new Intl.Segmenter(language, { granularity: "sentence" });
  const out: string[] = [];
  for (const { segment } of segmenter.segment(text)) {
    const piece = segment.trim();
    if (!piece) continue;
    if (out.length && !/[\p{L}\p{N}]/u.test(piece)) out[out.length - 1] += ` ${piece}`;
    else out.push(piece);
  }
  return out;
}
