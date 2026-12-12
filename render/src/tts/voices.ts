import type { Config } from "../config.js";

/** The voice id of an instructor's own cloned voice (BR-AIC-11); it is never in `list()` and always needs a `voiceSampleKey`. */
export const OWN_VOICE_ID = "own";

/**
 * One voice a lesson may be spoken in. Voices come from this list, or are the author's own (`own`, BR-AIC-11, 23, 24): a
 * preset voice is never cloned from anyone's recording.
 */
export interface Voice {
  id: string;
  engine: "piper" | "google" | "vieneu";
  label: string;
  /** VieNeu: the preset's name on the server (`GET /v1/voices`). */
  vieneuName?: string;
  /** VieNeu: the instructor's own cloned voice, enrolled for one build from their sample. */
  own?: boolean;
  /** Piper: the `.onnx` file name inside `PIPER_VOICES_DIR`. */
  file?: string;
  /** Google: the REST API's `voice.name` and `voice.languageCode`. */
  googleName?: string;
  languageCode?: string;
}

/**
 * Voice ids and what they map to. The VieNeu presets live on its server; the Piper files are fetched at image build (see render/Dockerfile and the README, which
 * lists each file's source and licence); the Google voices are offered only when Google credentials are configured.
 */
/** VieNeu-TTS v3 Turbo presets. The model is bilingual, so these carry no language code and speak `vi` and `en` lessons alike. */
const VIENEU_VOICES: Voice[] = [
  { id: "vieneu-mai-anh", engine: "vieneu", label: "Mai Anh (Bắc, nữ)", vieneuName: "Mai Anh" },
  { id: "vieneu-minh-quan", engine: "vieneu", label: "Minh Quân (Bắc, nam)", vieneuName: "Minh Quân" },
  { id: "vieneu-ngoc-huyen", engine: "vieneu", label: "Ngọc Huyền (Bắc, nữ)", vieneuName: "Ngọc Huyền" },
  { id: "vieneu-quang-son", engine: "vieneu", label: "Quang Sơn (Trung, nam)", vieneuName: "Quang Sơn" },
  { id: "vieneu-thai-son", engine: "vieneu", label: "Thái Sơn (Nam, nam)", vieneuName: "Thái Sơn" },
];

const OWN_VOICE: Voice = { id: OWN_VOICE_ID, engine: "vieneu", label: "Giọng của tôi", own: true };

const PIPER_VOICES: Voice[] = [{ id: "vi-vais1000", engine: "piper", label: "Tiếng Việt (vais1000)", file: "vi_VN-vais1000-medium.onnx", languageCode: "vi-VN" }];

const GOOGLE_VOICES: Voice[] = [
  { id: "google-vi-a", engine: "google", label: "Tiếng Việt (Google, nữ)", googleName: "vi-VN-Neural2-A", languageCode: "vi-VN" },
  { id: "google-vi-d", engine: "google", label: "Tiếng Việt (Google, nam)", googleName: "vi-VN-Neural2-D", languageCode: "vi-VN" },
  { id: "google-en-f", engine: "google", label: "English (Google, female)", googleName: "en-US-Neural2-F", languageCode: "en-US" },
  { id: "google-en-d", engine: "google", label: "English (Google, male)", googleName: "en-US-Neural2-D", languageCode: "en-US" },
];

export interface VoiceCatalog {
  list(): Voice[];
  /** The voice for an id, the default one for no id, the author's own voice for `own`, or null when the id is not in the list. */
  resolve(id: string | null | undefined): Voice | null;
}

export function buildVoiceCatalog(tts: Pick<Config["tts"], "defaultVoice" | "googleApiKey" | "googleCredentials">): VoiceCatalog {
  const googleOn = Boolean(tts.googleApiKey || tts.googleCredentials);
  const voices = [...VIENEU_VOICES, ...PIPER_VOICES, ...(googleOn ? GOOGLE_VOICES : [])];
  return {
    list: () => voices,
    resolve: (id) => (id === OWN_VOICE_ID ? OWN_VOICE : voices.find((v) => v.id === (id ? id : tts.defaultVoice)) ?? null),
  };
}
