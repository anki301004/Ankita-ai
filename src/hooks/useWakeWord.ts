import { useCallback, useEffect, useRef, useState } from "react";
import { isVoiceStopCommand } from "../lib/voiceCommands";
import {
  isSpeechRecognitionSupported,
  matchWakeWord,
  playWakeChime,
  PREFERRED_WAKE_PHRASE,
} from "../lib/wakeWord";

interface SpeechRecAlt {
  transcript: string;
}

interface SpeechRecResult {
  0: SpeechRecAlt;
  isFinal: boolean;
  length: number;
}

interface SpeechRecEvent {
  resultIndex?: number;
  results: ArrayLike<SpeechRecResult>;
}

interface SpeechRecErrorEvent {
  error?: string;
}

interface SpeechRecLike {
  lang: string;
  continuous: boolean;
  interimResults: boolean;
  maxAlternatives: number;
  start: () => void;
  stop: () => void;
  abort: () => void;
  onresult: ((ev: SpeechRecEvent) => void) | null;
  onerror: ((ev: SpeechRecErrorEvent) => void) | null;
  onend: (() => void) | null;
}

interface WakeLockSentinelLike {
  release: () => Promise<void>;
}

interface UseWakeWordOptions {
  enabled: boolean;
  paused: boolean;
  lang: string;
  /** Cooldown (ms) after ANKITA finishes speaking before re-arming mic, preventing self-triggering */
  resumeCooldownMs?: number;
  onWakeCommand: (command: string) => void;
  onStopCommand?: () => void;
  onWakeArmedChange?: (armed: boolean, partialText: string) => void;
  onPermissionDenied?: (message: string) => void;
}

/**
 * Browser foreground wake-word listener for "Hey ANKITA" / "Ankita" / "अंकिता".
 * NOTE: Uses the browser Web Speech API (requires active tab & internet in Chrome).
 * True offline/background wake word belongs in the internal Android APK's
 * dedicated WakeWordService / WakeWordEngine (mic standby only; offline model
 * not yet bundled). The optional FloatingOverlayService runs independently
 * without requiring microphone permission.
 * Automatically pauses while Ankita is speaking or Live Voice is active and applies
 * a post-TTS cooldown so she never triggers from her own speaker output.
 */
export function useWakeWord({
  enabled,
  paused,
  lang,
  resumeCooldownMs = 1500,
  onWakeCommand,
  onStopCommand,
  onWakeArmedChange,
  onPermissionDenied,
}: UseWakeWordOptions) {
  const [supported] = useState(() => isSpeechRecognitionSupported());
  const [listening, setListening] = useState(false);
  const [armed, setArmed] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const recognitionRef = useRef<SpeechRecLike | null>(null);
  const restartTimerRef = useRef<number | null>(null);
  const cooldownTimerRef = useRef<number | null>(null);
  const armedTimerRef = useRef<number | null>(null);
  const armedRef = useRef(false);
  const shouldRunRef = useRef(false);
  const wasPausedRef = useRef(paused);
  const wakeLockRef = useRef<WakeLockSentinelLike | null>(null);
  const lastTriggerAtRef = useRef(0);

  const onWakeCommandRef = useRef(onWakeCommand);
  const onStopCommandRef = useRef(onStopCommand);
  const onWakeArmedChangeRef = useRef(onWakeArmedChange);
  const onPermissionDeniedRef = useRef(onPermissionDenied);

  useEffect(() => {
    onWakeCommandRef.current = onWakeCommand;
  }, [onWakeCommand]);

  useEffect(() => {
    onStopCommandRef.current = onStopCommand;
  }, [onStopCommand]);

  useEffect(() => {
    onWakeArmedChangeRef.current = onWakeArmedChange;
  }, [onWakeArmedChange]);

  useEffect(() => {
    onPermissionDeniedRef.current = onPermissionDenied;
  }, [onPermissionDenied]);

  const clearArmed = useCallback(() => {
    if (armedTimerRef.current) {
      window.clearTimeout(armedTimerRef.current);
      armedTimerRef.current = null;
    }
    const wasArmed = armedRef.current;
    armedRef.current = false;
    setArmed(false);
    if (wasArmed) {
      onWakeArmedChangeRef.current?.(false, "");
    }
  }, []);

  const armFollowUp = useCallback(
    (partial = "") => {
      if (armedTimerRef.current) window.clearTimeout(armedTimerRef.current);
      armedRef.current = true;
      setArmed(true);
      onWakeArmedChangeRef.current?.(true, partial);
      armedTimerRef.current = window.setTimeout(() => {
        clearArmed();
      }, 7000);
    },
    [clearArmed]
  );

  const releaseWakeLock = useCallback(() => {
    const lock = wakeLockRef.current;
    wakeLockRef.current = null;
    if (lock) {
      void lock.release().catch(() => undefined);
    }
  }, []);

  const requestWakeLock = useCallback(async () => {
    try {
      const nav = navigator as unknown as {
        wakeLock?: { request: (type: "screen") => Promise<WakeLockSentinelLike> };
      };
      if (!nav.wakeLock || wakeLockRef.current) return;
      wakeLockRef.current = await nav.wakeLock.request("screen");
    } catch {
      // Optional enhancement; ignore on unsupported browsers or low battery
    }
  }, []);

  const stopRecognizer = useCallback(() => {
    if (restartTimerRef.current) {
      window.clearTimeout(restartTimerRef.current);
      restartTimerRef.current = null;
    }
    if (cooldownTimerRef.current) {
      window.clearTimeout(cooldownTimerRef.current);
      cooldownTimerRef.current = null;
    }
    const rec = recognitionRef.current;
    recognitionRef.current = null;
    if (rec) {
      rec.onresult = null;
      rec.onerror = null;
      rec.onend = null;
      try {
        rec.abort();
      } catch {
        // Ignore already-stopped errors
      }
    }
    setListening(false);
  }, []);

  const emergencyStop = useCallback(() => {
    shouldRunRef.current = false;
    clearArmed();
    stopRecognizer();
    releaseWakeLock();
    onStopCommandRef.current?.();
  }, [clearArmed, stopRecognizer, releaseWakeLock]);

  const startRecognizer = useCallback(() => {
    if (!supported || !shouldRunRef.current) return;
    if (recognitionRef.current) return;

    const win = window as unknown as {
      SpeechRecognition?: new () => SpeechRecLike;
      webkitSpeechRecognition?: new () => SpeechRecLike;
    };
    const Ctor = win.SpeechRecognition || win.webkitSpeechRecognition;
    if (!Ctor) return;

    try {
      const rec = new Ctor();
      rec.lang = lang;
      rec.continuous = true;
      rec.interimResults = true;
      rec.maxAlternatives = 1;

      rec.onresult = (event) => {
        const startIdx = event.resultIndex ?? 0;
        let finalText = "";
        let interimText = "";

        for (let i = startIdx; i < event.results.length; i++) {
          const result = event.results[i];
          const piece = result?.[0]?.transcript || "";
          if (result?.isFinal) {
            finalText += ` ${piece}`;
          } else {
            interimText += ` ${piece}`;
          }
        }

        const cleanFinal = finalText.trim();
        const cleanInterim = interimText.trim();

        // If already armed after saying "Hey ANKITA", capture the follow-up command
        if (armedRef.current) {
          if (cleanFinal) {
            const stripped = matchWakeWord(cleanFinal);
            const commandToSend = stripped.triggered
              ? stripped.command || ""
              : cleanFinal;
            if (commandToSend && isVoiceStopCommand(commandToSend)) {
              lastTriggerAtRef.current = Date.now();
              clearArmed();
              onStopCommandRef.current?.();
              return;
            }
            if (commandToSend) {
              lastTriggerAtRef.current = Date.now();
              clearArmed();
              onWakeCommandRef.current(commandToSend);
            }
          } else if (cleanInterim) {
            if (isVoiceStopCommand(cleanInterim)) {
              clearArmed();
              onStopCommandRef.current?.();
              return;
            }
            onWakeArmedChangeRef.current?.(true, cleanInterim);
          }
          return;
        }

        // Check for wake word in final or interim transcript
        const combined = cleanFinal || cleanInterim;
        if (!combined) return;

        const match = matchWakeWord(combined);
        if (!match.triggered) return;

        const now = Date.now();
        if (now - lastTriggerAtRef.current < 1600) return;

        if (match.command && cleanFinal) {
          // User said "Ankita <full command>" in one breath
          lastTriggerAtRef.current = now;
          playWakeChime();
          clearArmed();
          onWakeCommandRef.current(match.command);
        } else if (match.command && cleanInterim.length > 0) {
          // Still speaking after "Ankita..." — show live preview while waiting for final
          playWakeChime();
          lastTriggerAtRef.current = now;
          armFollowUp(match.command);
        } else if (cleanFinal) {
          // Bare "Ankita" / "Hey Ankita" — chime & listen for follow-up question
          lastTriggerAtRef.current = now;
          playWakeChime();
          armFollowUp("");
        }
      };

      rec.onerror = (ev) => {
        const errCode = ev?.error || "";
        if (errCode === "not-allowed" || errCode === "service-not-allowed") {
          shouldRunRef.current = false;
          const msg =
            "Microphone permission blocked. Allow mic access in your browser to use 'Ankita' wake word.";
          setError(msg);
          clearArmed();
          stopRecognizer();
          releaseWakeLock();
          onPermissionDeniedRef.current?.(msg);
        } else if (errCode === "audio-capture") {
          shouldRunRef.current = false;
          const msg = "No microphone detected on this device.";
          setError(msg);
          clearArmed();
          stopRecognizer();
          releaseWakeLock();
          onPermissionDeniedRef.current?.(msg);
        } else if (shouldRunRef.current && (errCode === "network" || errCode === "aborted")) {
          // Transient interruption (e.g., background tab or brief offline blip) — schedule smooth restart
          if (restartTimerRef.current) window.clearTimeout(restartTimerRef.current);
          restartTimerRef.current = window.setTimeout(() => {
            restartTimerRef.current = null;
            if (shouldRunRef.current && !recognitionRef.current) {
              startRecognizer();
            }
          }, 900);
        }
      };

      rec.onend = () => {
        recognitionRef.current = null;
        setListening(false);
        if (shouldRunRef.current) {
          if (restartTimerRef.current) window.clearTimeout(restartTimerRef.current);
          restartTimerRef.current = window.setTimeout(() => {
            restartTimerRef.current = null;
            startRecognizer();
          }, 250);
        }
      };

      recognitionRef.current = rec;
      setError(null);
      rec.start();
      setListening(true);
    } catch {
      recognitionRef.current = null;
      setListening(false);
    }
  }, [supported, lang, clearArmed, armFollowUp, stopRecognizer, releaseWakeLock]);

  useEffect(() => {
    const active = enabled && !paused && supported;
    const resumingFromPause = wasPausedRef.current && !paused;
    wasPausedRef.current = paused;
    shouldRunRef.current = active;

    if (active) {
      void requestWakeLock();
      if (resumingFromPause && resumeCooldownMs > 0) {
        // Cooldown prevents ANKITA's own speaker tail from re-triggering wake word
        cooldownTimerRef.current = window.setTimeout(() => {
          cooldownTimerRef.current = null;
          if (shouldRunRef.current && !recognitionRef.current) {
            startRecognizer();
          }
        }, resumeCooldownMs);
      } else {
        startRecognizer();
      }
    } else {
      clearArmed();
      stopRecognizer();
      if (!enabled) releaseWakeLock();
    }

    return () => {
      shouldRunRef.current = false;
      stopRecognizer();
    };
  }, [
    enabled,
    paused,
    supported,
    resumeCooldownMs,
    startRecognizer,
    stopRecognizer,
    clearArmed,
    requestWakeLock,
    releaseWakeLock,
  ]);

  useEffect(() => {
    const handleVisibility = () => {
      if (enabled && !paused) {
        if (document.visibilityState === "visible") {
          void requestWakeLock();
        }
        if (!recognitionRef.current) {
          shouldRunRef.current = true;
          startRecognizer();
        }
      }
    };
    document.addEventListener("visibilitychange", handleVisibility);
    return () => {
      document.removeEventListener("visibilitychange", handleVisibility);
      if (!enabled) releaseWakeLock();
    };
  }, [enabled, paused, requestWakeLock, releaseWakeLock, startRecognizer]);

  // Keep wake listener alive if browser pauses/ends recognizer silently during backgrounding
  useEffect(() => {
    if (!enabled || paused || !supported) return;
    const interval = window.setInterval(() => {
      if (shouldRunRef.current && !recognitionRef.current && !restartTimerRef.current) {
        startRecognizer();
      }
    }, 4000);
    return () => window.clearInterval(interval);
  }, [enabled, paused, supported, startRecognizer]);

  // Expose subtle Media Session status so mobile/desktop browsers prioritize active wake mode
  useEffect(() => {
    if (!enabled) return;
    try {
      const nav = navigator as Navigator & {
        mediaSession?: {
          metadata?: unknown;
          playbackState?: string;
        };
      };
      if (nav.mediaSession && typeof MediaMetadata !== "undefined") {
        nav.mediaSession.metadata = new MediaMetadata({
          title: 'Listening for "Ankita"',
          artist: "ANKITA Voice Assistant",
        });
        nav.mediaSession.playbackState = paused ? "paused" : "playing";
      }
    } catch {
      // Optional enhancement
    }
  }, [enabled, paused]);

  return {
    supported,
    listening,
    armed,
    error,
    preferredPhrase: PREFERRED_WAKE_PHRASE,
    engineMode: "web_speech_foreground" as const,
    cancelArmed: clearArmed,
    emergencyStop,
  };
}
