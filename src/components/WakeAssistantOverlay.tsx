import React, { useEffect, useState } from "react";
import { ArrowUp, MicOff, Phone, Square, X } from "lucide-react";
import { AnkitaOrb } from "./AnkitaOrb";

export type WakePhase = "idle" | "triggered" | "thinking" | "speaking";

interface WakeAssistantOverlayProps {
  phase: WakePhase;
  heardText: string;
  replyText: string;
  onStopSpeaking: () => void;
  onOpenLiveVoice: () => void;
  onFollowUp?: (text: string) => void;
  onTurnOffWakeWord?: () => void;
  onDismiss: () => void;
}

export function WakeAssistantOverlay({
  phase,
  heardText,
  replyText,
  onStopSpeaking,
  onOpenLiveVoice,
  onFollowUp,
  onTurnOffWakeWord,
  onDismiss,
}: WakeAssistantOverlayProps) {
  const [cadenceLevel, setCadenceLevel] = useState(0);
  const [followUp, setFollowUp] = useState("");

  // Smooth organic speech-cadence energy wave while browser TTS speaks or wake listens
  useEffect(() => {
    if (phase !== "speaking" && phase !== "triggered") {
      setCadenceLevel(0);
      return;
    }

    let rafId = 0;
    const start = performance.now();
    const tick = (now: number) => {
      const t = (now - start) / 1000;
      const value =
        phase === "speaking"
          ? 0.25 +
            0.35 * Math.abs(Math.sin(t * 7.2)) +
            0.28 * Math.abs(Math.sin(t * 3.1 + 0.8))
          : 0.16 + 0.22 * Math.abs(Math.sin(t * 2.8));
      setCadenceLevel(Math.min(1, value));
      rafId = window.requestAnimationFrame(tick);
    };
    rafId = window.requestAnimationFrame(tick);
    return () => window.cancelAnimationFrame(rafId);
  }, [phase]);

  useEffect(() => {
    if (phase === "idle") {
      setFollowUp("");
    }
  }, [phase]);

  if (phase === "idle") return null;

  const orbState =
    phase === "triggered"
      ? "listening"
      : phase === "thinking"
      ? "thinking"
      : "speaking";

  const statusLabel =
    phase === "triggered"
      ? "Listening..."
      : phase === "thinking"
      ? "Ankita is thinking..."
      : "Ankita is speaking";

  const previewReply = replyText
    .replace(/```[\s\S]*?```/g, "")
    .replace(/[#*_`>]/g, "")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, 260);

  const handleFollowUpSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const clean = followUp.trim();
    if (!clean || !onFollowUp) return;
    setFollowUp("");
    onFollowUp(clean);
  };

  return (
    <div
      role="status"
      aria-live="polite"
      className="ankita-sheet-in fixed right-3 bottom-18 left-3 z-[58] mx-auto max-w-lg overflow-hidden rounded-3xl border border-[#DDE2E8]/80 bg-white/95 shadow-[0_24px_64px_-14px_rgba(34,211,238,0.4)] backdrop-blur-xl md:bottom-5 dark:border-[#1E2940]/90 dark:bg-[#0B101B]/95"
    >
      {/* Signature Gemini cyan → purple → indigo glowing rim */}
      <div className="h-[3px] w-full bg-gradient-to-r from-[#22D3EE] via-[#A855F7] to-[#3B82F6]" />

      <div className="p-4">
        <div className="flex items-center justify-between gap-3">
          <div className="flex min-w-0 items-center gap-3.5">
            <AnkitaOrb state={orbState} level={cadenceLevel} size="md" />
            <div className="min-w-0">
              <p className="text-xs font-semibold text-[#0F5C6E] dark:text-[#22D3EE]">
                {statusLabel}
              </p>
              {heardText ? (
                <p className="mt-0.5 truncate text-sm font-medium text-[#141923] dark:text-[#EDF2FA]">
                  &ldquo;{heardText}&rdquo;
                </p>
              ) : (
                <p className="mt-0.5 truncate text-xs text-[#525C6E] dark:text-[#94A3B8]">
                  Go ahead, I&apos;m listening...
                </p>
              )}
            </div>
          </div>

          <div className="flex shrink-0 items-center gap-1">
            {onTurnOffWakeWord && (
              <button
                type="button"
                onClick={onTurnOffWakeWord}
                title="Turn off 'Ankita' wake listening"
                aria-label="Turn off wake word"
                className="inline-flex h-9 items-center gap-1 rounded-xl border border-[#DDE2E8] px-2.5 text-[11px] font-medium text-[#525C6E] hover:border-rose-400/60 hover:text-rose-600 dark:border-[#1E2940] dark:text-[#94A3B8] dark:hover:text-rose-400"
              >
                <MicOff className="h-3.5 w-3.5" />
                <span className="hidden sm:inline">Turn off</span>
              </button>
            )}
            <button
              type="button"
              onClick={onDismiss}
              aria-label="Close voice assistant card"
              className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
            >
              <X className="h-4 w-4" />
            </button>
          </div>
        </div>

        {previewReply && (
          <p className="mt-3 line-clamp-4 rounded-2xl border border-[#EDF0F4] bg-[#F6F7F9] px-3.5 py-2.5 text-xs leading-relaxed text-[#141923] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]">
            {previewReply}
            {replyText.length > 260 ? "…" : ""}
          </p>
        )}

        <div className="mt-3 flex flex-wrap items-center gap-2">
          {onFollowUp && (
            <form onSubmit={handleFollowUpSubmit} className="flex min-w-[180px] flex-1 items-center gap-1.5">
              <input
                type="text"
                value={followUp}
                onChange={(e) => setFollowUp(e.target.value)}
                placeholder="Ask follow-up or @app..."
                className="min-h-[36px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
              />
              <button
                type="submit"
                disabled={!followUp.trim()}
                aria-label="Send follow-up"
                className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-gradient-to-r from-[#0891B2] to-[#7C3AED] text-white disabled:opacity-40"
              >
                <ArrowUp className="h-4 w-4" />
              </button>
            </form>
          )}
          <div className="ml-auto flex items-center gap-2">
            {phase === "speaking" && (
              <button
                type="button"
                onClick={onStopSpeaking}
                className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#1E2940] dark:text-[#EDF2FA]"
              >
                <Square className="h-3 w-3 fill-current" />
                <span>Stop</span>
              </button>
            )}
            <button
              type="button"
              onClick={onOpenLiveVoice}
              className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-3.5 text-xs font-semibold text-white hover:bg-[#0B4654] dark:bg-gradient-to-r dark:from-[#22D3EE] dark:to-[#A855F7] dark:text-[#05070D]"
            >
              <Phone className="h-3.5 w-3.5" />
              <span>Talk Live</span>
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
