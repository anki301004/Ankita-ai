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

/**
 * Picks the best device-native SpeechSynthesisVoice for Hindi/Hinglish/English,
 * preferring offline local voices when available so fallback works without cloud TTS.
 */
export function selectPreferredSpeechVoice(
  voices: SpeechSynthesisVoice[],
  langTag: DetectedVoiceLang
): SpeechSynthesisVoice | null {
  if (!voices.length) return null;
  const targetLower = langTag.toLowerCase();
  const targetPrefix = targetLower.split("-")[0];

  const exactLocal = voices.find(
    (v) => v.lang.toLowerCase() === targetLower && v.localService
  );
  if (exactLocal) return exactLocal;

  const exactAny = voices.find((v) => v.lang.toLowerCase() === targetLower);
  if (exactAny) return exactAny;

  const prefixLocal = voices.find(
    (v) => v.lang.toLowerCase().startsWith(targetPrefix) && v.localService
  );
  if (prefixLocal) return prefixLocal;

  const prefixAny = voices.find((v) =>
    v.lang.toLowerCase().startsWith(targetPrefix)
  );
  if (prefixAny) return prefixAny;

  if (targetPrefix === "en") {
    const enIn = voices.find((v) => v.lang.toLowerCase().startsWith("en-"));
    if (enIn) return enIn;
  }

  return voices.find((v) => v.default) || voices[0] || null;
}
