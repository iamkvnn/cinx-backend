import lexicon from "./lexicon.json" with { type: "json" };

/** What `prepareSpeechText` reads; the shipped data is `lexicon.json`, and a test or a tuning run passes its own. */
export interface SpeechLexicon {
  /** ALL-CAPS tokens that are read letter by letter and so keep their case (SQL, API). Upper case. */
  acronyms: readonly string[];
  /** Per language, a whole word (or hyphenated term) and the spelling the engine reads right. Case-sensitive, so list each case. */
  replacements: Readonly<Record<string, Readonly<Record<string, string>>>>;
}

const LETTER_OR_DIGIT = "\\p{L}\\p{N}";
const escapeRegExp = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
// 3+ capital letters not touching another letter or digit ("UTF8" and "ĐIỀU" are left alone)
const ALL_CAPS = new RegExp(`(?<![${LETTER_OR_DIGIT}])[A-Z]{3,}(?![${LETTER_OR_DIGIT}])`, "gu");
const HAS_VOWEL = /[AEIOUY]/;

/**
 * Makes narration friendlier to VieNeu before it is spoken (the subtitles keep the author's text):
 * 1. whole-word replacements from the lexicon for the lesson's language ("B-Tree" -> "bi tri");
 * 2. an ALL-CAPS token of 3+ letters that has a vowel is an ordinary word shouted (SELECT, INDEX) and is lowercased, unless it is
 *    a listed acronym; a token with no vowel (MVCC, HTML) is an initialism and stays, so it is read letter by letter.
 * Pure: the same text and lexicon always give the same text.
 */
export function prepareSpeechText(text: string, language: string, lex: SpeechLexicon = lexicon): string {
  const entries = Object.entries(lex.replacements[language] ?? {}).sort(([a], [b]) => b.length - a.length);
  let out = text;
  for (const [from, to] of entries) {
    if (!from) continue;
    out = out.replace(new RegExp(`(?<![${LETTER_OR_DIGIT}])${escapeRegExp(from)}(?![${LETTER_OR_DIGIT}])`, "gu"), () => to);
  }
  const keep = new Set(lex.acronyms.map((a) => a.toUpperCase()));
  return out.replace(ALL_CAPS, (token) => (keep.has(token) || !HAS_VOWEL.test(token) ? token : token.toLowerCase()));
}
