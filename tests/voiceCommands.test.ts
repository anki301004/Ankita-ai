import { test } from "node:test";
import assert from "node:assert/strict";
import {
  CURATED_VOICE_OPTIONS,
  DEFAULT_VOICE_ID,
  INDIAN_FEMALE_CURATED_VOICES,
  buildTtsSpeechStyle,
  detectSpokenLanguage,
  getFriendlyMicErrorMessage,
  isVoiceStopCommand,
  selectPreferredSpeechVoice,
} from "../src/lib/voiceCommands.ts";
import { DEFAULT_PREFS } from "../src/lib/storage.ts";
import { matchWakeWord, PREFERRED_WAKE_PHRASE } from "../src/lib/wakeWord.ts";

test("preferred wake phrase is Hey ANKITA", () => {
  assert.equal(PREFERRED_WAKE_PHRASE, "Hey ANKITA");
});

test("matchWakeWord handles English, Hinglish, and Hindi Devanagari", () => {
  const m1 = matchWakeWord("Hey ANKITA what is Ohm's law");
  assert.equal(m1.triggered, true);
  assert.equal(m1.command, "what is Ohm's law");

  const m2 = matchWakeWord("Hey Ankita");
  assert.equal(m2.triggered, true);
  assert.equal(m2.command, "");

  const m3 = matchWakeWord("Suno ankita torch on karo");
  assert.equal(m3.triggered, true);
  assert.equal(m3.command, "torch on karo");

  const m4 = matchWakeWord("हे अंकिता, मुझे बताओ");
  assert.equal(m4.triggered, true);
  assert.equal(m4.command, "मुझे बताओ");

  const m5 = matchWakeWord("What is the capital of India?");
  assert.equal(m5.triggered, false);
});

test("isVoiceStopCommand matches Hindi/Hinglish/English stop commands without false positives", () => {
  for (const phrase of [
    "stop",
    "Stop!",
    "Ruko",
    "Hey Ankita ruko",
    "Cancel",
    "bas karo",
    "chup ho jao",
    "band karo",
    "never mind",
    "रुको",
    "बस",
    "बंद करो",
    "रद्द करो",
  ]) {
    assert.equal(isVoiceStopCommand(phrase), true, `Expected stop match for: ${phrase}`);
  }

  for (const phrase of [
    "explain what stop signs mean",
    "how do I cancel a train ticket on IRCTC",
    "tell me about bus stop near Gaya",
    "please stop the photosynthesis diagram explanation and explain mitosis",
  ]) {
    assert.equal(
      isVoiceStopCommand(phrase),
      false,
      `Did not expect false stop match for: ${phrase}`
    );
  }
});

test("detectSpokenLanguage identifies Hindi, Hinglish, and English", () => {
  assert.deepEqual(detectSpokenLanguage("न्यूटन का पहला नियम बताओ"), {
    bcp47: "hi-IN",
    label: "Hindi",
  });
  assert.deepEqual(detectSpokenLanguage("Ankita mera syllabus kaise complete karu"), {
    bcp47: "en-IN",
    label: "Hinglish",
  });
  assert.deepEqual(detectSpokenLanguage("Explain Newton's first law simply"), {
    bcp47: "en-IN",
    label: "English",
  });
});

test("getFriendlyMicErrorMessage returns clear recovery text", () => {
  const denied = getFriendlyMicErrorMessage(Object.assign(new Error("Permission denied"), { name: "NotAllowedError" }));
  assert.match(denied, /Microphone permission was denied/i);

  const missing = getFriendlyMicErrorMessage(Object.assign(new Error("Not found"), { name: "NotFoundError" }));
  assert.match(missing, /No microphone was found/i);

  const busy = getFriendlyMicErrorMessage(Object.assign(new Error("in use"), { name: "NotReadableError" }));
  assert.match(busy, /busy in another app/i);
});

test("selectPreferredSpeechVoice prefers local matching locale voice", () => {
  const mockVoices = [
    { name: "Remote EN", lang: "en-US", localService: false, default: true },
    { name: "Cloud HI", lang: "hi-IN", localService: false, default: false },
    { name: "Offline HI", lang: "hi-IN", localService: true, default: false },
    { name: "Offline EN-IN", lang: "en-IN", localService: true, default: false },
  ] as unknown as SpeechSynthesisVoice[];

  assert.equal(selectPreferredSpeechVoice(mockVoices, "hi-IN")?.name, "Offline HI");
  assert.equal(selectPreferredSpeechVoice(mockVoices, "en-IN")?.name, "Offline EN-IN");
});

test("default and curated voices prioritize approved Indian female voices", () => {
  assert.equal(DEFAULT_VOICE_ID, "en-in-podcaster-11");
  assert.equal(DEFAULT_PREFS.voiceName, "en-in-podcaster-11");
  assert.deepEqual(
    INDIAN_FEMALE_CURATED_VOICES.map((v) => v.id),
    ["en-in-podcaster-11", "en-in-assistant-3", "en-in-csagent-5", "en-in-tutor-2"]
  );
  assert.ok(INDIAN_FEMALE_CURATED_VOICES.every((v) => v.gender === "female" && v.language === "en-IN"));
  assert.equal(CURATED_VOICE_OPTIONS[0].id, "en-in-podcaster-11");
  assert.ok(CURATED_VOICE_OPTIONS.some((v) => v.id === "Kore"));
});

test("buildTtsSpeechStyle tailors Hindi and Hinglish/English Indian female tone", () => {
  const hiStyle = buildTtsSpeechStyle("hi-IN");
  assert.match(hiStyle, /Indian female/i);
  assert.match(hiStyle, /Hindi/i);

  const enStyle = buildTtsSpeechStyle("en-IN");
  assert.match(enStyle, /Indian female/i);
  assert.match(enStyle, /Hinglish/i);

  assert.equal(buildTtsSpeechStyle("en-IN", "Calm study coach"), "Calm study coach");
});

test("selectPreferredSpeechVoice prefers female hi-IN/en-IN voices over male and en-US voices", () => {
  const mockVoices = [
    { name: "Google US English Female", lang: "en-US", localService: true, default: true },
    { name: "Microsoft Rishi - English (India)", lang: "en-IN", localService: true, default: false },
    { name: "en-in-x-ene-local", lang: "en-IN", localService: true, default: false },
    { name: "Microsoft Hemant - Hindi (India)", lang: "hi-IN", localService: true, default: false },
    { name: "hi-in-x-hia-local", lang: "hi-IN", localService: false, default: false },
    { name: "hi-in-x-hid-local", lang: "hi-IN", localService: true, default: false },
  ] as unknown as SpeechSynthesisVoice[];

  assert.equal(selectPreferredSpeechVoice(mockVoices, "en-IN")?.name, "en-in-x-ene-local");
  assert.equal(selectPreferredSpeechVoice(mockVoices, "hi-IN")?.name, "hi-in-x-hia-local");

  // When only Indian English female exists for a Hindi utterance, prefer it over en-US
  const noHiVoices = mockVoices.filter((v) => v.lang !== "hi-IN");
  assert.equal(selectPreferredSpeechVoice(noHiVoices, "hi-IN")?.name, "en-in-x-ene-local");
});

test("selectPreferredSpeechVoice prefers explicit female Indian voice over neutral/male same locale", () => {
  const mockVoices = [
    { name: "Google English (India) Male", lang: "en-IN", localService: true, default: true },
    { name: "Google English (India)", lang: "en-IN", localService: true, default: false },
    { name: "Microsoft Neerja Online (Natural) - English (India)", lang: "en-IN", localService: false, default: false },
  ] as unknown as SpeechSynthesisVoice[];

  assert.equal(
    selectPreferredSpeechVoice(mockVoices, "en-IN")?.name,
    "Microsoft Neerja Online (Natural) - English (India)"
  );
});
