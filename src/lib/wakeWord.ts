/**
 * Cross-device wake-word detector prioritizing "Hey ANKITA" along with
 * "Ankita" / "Okay Ankita" / "Suno Ankita" / "अंकिता".
 * Uses pure matching (no network / zero quota) so it works offline too.
 */

export const PREFERRED_WAKE_PHRASE = "Hey ANKITA";

export interface WakeMatch {
  triggered: boolean;
  /** Any command spoken after the wake word (e.g. "what is the weather in Gaya") */
  command: string;
  /** The wake phrase that matched */
  matchedPhrase: string;
}

/**
 * Normalizes a transcript and checks if the user addressed Ankita.
 * Handles English, Hinglish, Hindi (Devanagari), and common speech-recognition spellings.
 */
export function matchWakeWord(rawTranscript: string): WakeMatch {
  const original = rawTranscript.trim();
  if (!original) {
    return { triggered: false, command: "", matchedPhrase: "" };
  }

  // Matches optional greeting prefix + Ankita (Latin phonetic variants or Devanagari)
  const wakeRegex =
    /(?:^|[\s,.!?])((?:hey|hay|hi|hello|ok|okay|oye|suno|sun|namaste|हे|हाय|हेलो|ओके|सुनो|अरे)\s+)?(ankita|ankeeta|ankitha|an\s+kita|ankit\s*a|अंकिता|अंकित\s*आ)(?:[\s,.:;!?।-]+|$)/i;

  const match = wakeRegex.exec(original);
  if (!match) {
    return { triggered: false, command: "", matchedPhrase: "" };
  }

  const matchedPhrase = match[0].replace(/^[\s,.!?]+|[\s,.:;!?।-]+$/g, "").trim();
  const afterIndex = match.index + match[0].length;
  const trailing = original
    .slice(afterIndex)
    .replace(/^[\s,.:;!?।-]+/, "")
    .trim();

  return {
    triggered: true,
    command: trailing,
    matchedPhrase,
  };
}

/**
 * Plays a short, friendly two-tone wake activation chime (like a smart assistant ping).
 */
export function playWakeChime(): void {
  try {
    const AudioCtx =
      window.AudioContext ||
      (window as unknown as { webkitAudioContext?: typeof AudioContext })
        .webkitAudioContext;
    if (!AudioCtx) return;

    const ctx = new AudioCtx();
    void ctx.resume().catch(() => undefined);

    const now = ctx.currentTime + 0.01;
    const notes = [
      { freq: 523.25, delay: 0, dur: 0.14 }, // C5
      { freq: 783.99, delay: 0.11, dur: 0.22 }, // G5
    ];

    for (const n of notes) {
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = "sine";
      osc.frequency.setValueAtTime(n.freq, now + n.delay);
      gain.gain.setValueAtTime(0.0001, now + n.delay);
      gain.gain.exponentialRampToValueAtTime(0.18, now + n.delay + 0.02);
      gain.gain.exponentialRampToValueAtTime(0.0001, now + n.delay + n.dur);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now + n.delay);
      osc.stop(now + n.delay + n.dur + 0.03);
    }

    window.setTimeout(() => {
      void ctx.close().catch(() => undefined);
    }, 600);
  } catch {
    // Ignore audio context autoplay restrictions
  }

  try {
    navigator.vibrate?.([40]);
  } catch {
    // Ignore vibrate errors on desktop/iOS
  }
}

export function isSpeechRecognitionSupported(): boolean {
  if (typeof window === "undefined") return false;
  const w = window as unknown as {
    SpeechRecognition?: unknown;
    webkitSpeechRecognition?: unknown;
  };
  return Boolean(w.SpeechRecognition || w.webkitSpeechRecognition);
}
