/**
 * Shared Hindi, Hinglish, and English voice command helpers for ANKITA.
 * Pure local logic (zero API calls, zero cost, works offline).
 */

export type DetectedVoiceLang = "hi-IN" | "en-IN";

export interface VoiceLanguageResult {
  bcp47: DetectedVoiceLang;
  label: "Hindi" | "Hinglish" | "English";
}

const DEVANAGARI_RE = /[\u0900-\u097F]/;

const HINGLISH_MARKERS_RE =
  /\b(kya|kaise|kaisa|kaisi|karo|kardo|kijiye|batao|bataye|bata|ruko|ruk|chup|band|mera|meri|mere|mujhe|aap|tum|hum|hai|hain|nahi|nhi|haan|acha|accha|theek|thik|abhi|subah|shaam|raat|kal|aaj|kitna|kitni|kaun|kahan|kyu|kyun|yaar|bhai|dost|suno|sun|chalu|kholo|khol|likho|likh|bhejo|bhej|padho|samjhao|samajh)\b/i;

/**
 * Matches explicit spoken Stop / Cancel / Barge-in commands in English, Hindi, and Hinglish.
 * Intentionally strict so normal questions like "explain stop signs" do NOT trigger cancellation.
 */
const STOP_COMMAND_RE =
  /^(?:(?:hey|hay|hi|ok|okay|oye|suno|sun|please|ankita|ankeeta|ankitha|हे|सुनो|अंकिता)\s+)*(?:stop|stop\s+it|stop\s+now|stop\s+speaking|stop\s+talking|shut\s+up|be\s+quiet|quiet|cancel|cancel\s+it|never\s*mind|pause|hold\s+on|wait|enough|abort|ruko|ruk|ruk\s+jao|ruk\s+ja|bas|bas\s+karo|bas\s+kar|chup|chup\s+ho\s+jao|chup\s+karo|shant|band\s+karo|band\s+kar|hatao|rehne\s+do|rehnedo|रुको|रुक\s*जाओ|रुक|बस|बस\s*करो|चुप|चुप\s*हो\s*जाओ|शांत|बंद\s*करो|रद्द\s*करो|कैंसल|स्टॉप|रहने\s*दो)(?:\s+(?:please|now|it|ankita|yaar|bhai|abhi|अंकिता|यार|भाई))*[.!?,;:।]*$/i;

export function isVoiceStopCommand(rawTranscript: string): boolean {
  const cleaned = rawTranscript.trim().replace(/\s+/g, " ");
  if (!cleaned || cleaned.length > 64) return false;
  return STOP_COMMAND_RE.test(cleaned);
}

/**
 * Detects whether spoken/text input is Hindi (Devanagari), Hinglish, or English
 * and returns the best BCP-47 tag for SpeechRecognition / device-native TTS.
 */
export function detectSpokenLanguage(text: string): VoiceLanguageResult {
  const clean = text.trim();
  if (!clean) {
    return { bcp47: "en-IN", label: "English" };
  }
  if (DEVANAGARI_RE.test(clean)) {
    return { bcp47: "hi-IN", label: "Hindi" };
  }
  if (HINGLISH_MARKERS_RE.test(clean)) {
    return { bcp47: "en-IN", label: "Hinglish" };
  }
  return { bcp47: "en-IN", label: "English" };
}

/**
 * Translates browser / WebView getUserMedia errors into clear, actionable guidance.
 */
export function getFriendlyMicErrorMessage(err: unknown): string {
  const name =
    typeof err === "object" && err !== null && "name" in err
      ? String((err as { name?: unknown }).name || "")
      : "";
  const rawMessage = err instanceof Error ? err.message : String(err || "");
  const lower = `${name} ${rawMessage}`.toLowerCase();

  if (
    name === "NotAllowedError" ||
    name === "PermissionDeniedError" ||
    lower.includes("permission denied") ||
    lower.includes("not allowed")
  ) {
    return "Microphone permission was denied. Allow Microphone access in browser site settings (or Android App Info → Permissions → Microphone) and tap Talk Live again.";
  }

  if (
    name === "NotFoundError" ||
    name === "DevicesNotFoundError" ||
    lower.includes("no microphone") ||
    lower.includes("requested device not found")
  ) {
    return "No microphone was found on this device. Connect a mic or headset and retry.";
  }

  if (
    name === "NotReadableError" ||
    name === "TrackStartError" ||
    lower.includes("could not start audio source") ||
    lower.includes("in use")
  ) {
    return "Your microphone is currently busy in another app (like a call or recorder). Close it and try again.";
  }

  if (name === "AbortError" || lower.includes("aborted")) {
    return "Microphone start was interrupted. Tap Start again.";
  }

  return rawMessage || "Could not start the microphone. Check permissions and try again.";
}

export interface CuratedVoiceOption {
  id: string;
  label: string;
  gender: "female" | "male";
  language: string;
  isIndian?: boolean;
}

export const DEFAULT_VOICE_ID = "en-in-podcaster-11";

export const DEFAULT_TTS_STYLE =
  "Natural, warm, friendly, and clear Indian female voice";

export const INDIAN_FEMALE_CURATED_VOICES: CuratedVoiceOption[] = [
  {
    id: "en-in-podcaster-11",
    label: "Ankita — Indian Female (Clear & Friendly)",
    gender: "female",
    language: "en-IN",
    isIndian: true,
  },
  {
    id: "en-in-assistant-3",
    label: "Indian Female — Warm & Engaging",
    gender: "female",
    language: "en-IN",
    isIndian: true,
  },
  {
    id: "en-in-csagent-5",
    label: "Indian Female — Friendly Medium",
    gender: "female",
    language: "en-IN",
    isIndian: true,
  },
  {
    id: "en-in-tutor-2",
    label: "Indian Female — Study Tutor",
    gender: "female",
    language: "en-IN",
    isIndian: true,
  },
];

export const CURATED_VOICE_OPTIONS: CuratedVoiceOption[] = [
  ...INDIAN_FEMALE_CURATED_VOICES,
  { id: "Kore", label: "Kore (Warm, US)", gender: "female", language: "en-US" },
  { id: "Zephyr", label: "Zephyr (Bright, US)", gender: "female", language: "en-US" },
  { id: "Aoede", label: "Aoede (Calm, US)", gender: "female", language: "en-US" },
  { id: "Leda", label: "Leda (Soft, US)", gender: "female", language: "en-US" },
  { id: "Puck", label: "Puck (Lively, US)", gender: "male", language: "en-US" },
  { id: "Charon", label: "Charon (Deep, US)", gender: "male", language: "en-US" },
  { id: "Fenrir", label: "Fenrir (Bold, US)", gender: "male", language: "en-US" },
  { id: "Orus", label: "Orus (Steady, US)", gender: "male", language: "en-US" },
];

/**
 * Builds the speech_metadata style instruction for Gemini TTS based on detected
 * Hindi/Hinglish/English language while preserving caller-provided overrides.
 */
export function buildTtsSpeechStyle(
  langTag: DetectedVoiceLang,
  customStyle?: string
): string {
  const trimmed = typeof customStyle === "string" ? customStyle.trim().slice(0, 140) : "";
  if (trimmed) return trimmed;
  if (langTag === "hi-IN") {
    return `${DEFAULT_TTS_STYLE} speaking natural conversational Hindi (India)`;
  }
  return `${DEFAULT_TTS_STYLE} speaking natural Indian English and Hinglish`;
}

const FEMALE_VOICE_NAME_RE =
  /\bfemale\b|\b(heera|kalpana|swara|neerja|ananya|kavya|aditi|raveena|lekha|veena|priya|shruti|pooja|aishwarya|diya|isha|nisha|meera|samantha|karen|moira|tessa|zira|susan|aria|jenny|sonia|libby|sara|emma|clara|maya)\b|(?:en-in-x-en[ace]|hi-in-x-hi[ace])[-_]/i;

const MALE_VOICE_NAME_RE =
  /\bmale\b|\b(hemant|rishi|ravi|prabhat|madhur|vikram|karan|kabir|arjun|rahul|amit|rohan|suresh|raj|daniel|george|david|mark|alex|fred|oliver|thomas|guy|andrew|brian|christopher|puck|charon|fenrir|orus)\b|(?:en-in-x-en[bdf]|hi-in-x-hi[bdf])[-_]/i;

function classifyVoiceGenderHint(
  voice: Pick<SpeechSynthesisVoice, "name">
): "female" | "male" | "unknown" {
  const name = voice.name || "";
  if (FEMALE_VOICE_NAME_RE.test(name)) return "female";
  if (MALE_VOICE_NAME_RE.test(name)) return "male";
  return "unknown";
}

function scoreBrowserVoice(
  voice: SpeechSynthesisVoice,
  langTag: DetectedVoiceLang
): number {
  const lang = (voice.lang || "").toLowerCase();
  const targetLower = langTag.toLowerCase();
  const targetPrefix = targetLower.split("-")[0];
  const altIndianLower = targetLower === "hi-in" ? "en-in" : "hi-in";
  const gender = classifyVoiceGenderHint(voice);

  let score = 0;

  // Locale tier (Indian locales strongly outrank foreign locales such as en-US)
  if (lang === targetLower) {
    score += 1000;
  } else if (lang === altIndianLower) {
    score += 650;
  } else if (lang.startsWith(`${targetPrefix}-`) || lang === targetPrefix) {
    score += 500;
  } else if (lang.startsWith("en-")) {
    score += 200;
  } else if (voice.default) {
    score += 50;
  }

  // Gender preference: strongly prefer female, avoid male when alternatives exist
  if (gender === "female") {
    score += 120;
  } else if (gender === "unknown") {
    score += 40;
  } else {
    score -= 150;
  }

  // Prefer offline local voices when locale & gender tier match
  if (voice.localService) {
    score += 25;
  }

  // Tie-break slightly on default marker
  if (voice.default) {
    score += 5;
  }

  return score;
}

/**
 * Picks the best device-native SpeechSynthesisVoice for Hindi/Hinglish/English.
 * Strongly prefers female hi-IN/en-IN voices (and offline local voices when tied)
 * and avoids en-US or male voices whenever an Indian female/neutral option exists.
 */
export function selectPreferredSpeechVoice(
  voices: SpeechSynthesisVoice[],
  langTag: DetectedVoiceLang
): SpeechSynthesisVoice | null {
  if (!voices.length) return null;

  let best: SpeechSynthesisVoice | null = null;
  let bestScore = Number.NEGATIVE_INFINITY;

  for (const voice of voices) {
    const s = scoreBrowserVoice(voice, langTag);
    if (s > bestScore) {
      bestScore = s;
      best = voice;
    }
  }

  return best || voices.find((v) => v.default) || voices[0] || null;
}
