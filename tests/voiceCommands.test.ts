import { test } from "node:test";
import assert from "node:assert/strict";
import {
  detectSpokenLanguage,
  getFriendlyMicErrorMessage,
  isVoiceStopCommand,
  selectPreferredSpeechVoice,
} from "../src/lib/voiceCommands.ts";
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
