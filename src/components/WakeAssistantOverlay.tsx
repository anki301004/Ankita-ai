import React, { useEffect, useState } from "react";
import { Phone, Square, X } from "lucide-react";
import { AnkitaOrb } from "./AnkitaOrb";

export type WakePhase = "idle" | "triggered" | "thinking" | "speaking";

interface WakeAssistantOverlayProps {
  phase: WakePhase;
  heardText: string;
  replyText: string;
  onStopSpeaking: () => void;
  onOpenLiveVoice: () => void;
  onDismiss: () => void;
}

export function WakeAssistantOverlay({
  phase,
  heardText,
  replyText,
  onStopSpeaking,
  onOpenLiveVoice,
  onDismiss,
}: WakeAssistantOverlayProps) {
  const [cadenceLevel, setCadenceLevel] = useState(0);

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

  return (
    <div
      role="status"
      aria-live="polite"
      className="ankita-sheet-in fixed right-3 bottom-18 left-3 z-[58] mx-auto max-w-lg overflow-hidden rounded-3xl border border-[#DDE2E8]/80 bg-white/95 shadow-[0_24px_64px_-18px_rgba(7,25,33,0.45)] backdrop-blur-xl md:bottom-5 dark:border-[#283140]/90 dark:bg-[#121922]/95"
    >
      {/* Subtle luminous top rim */}
      <div className="h-[2px] w-full bg-gradient-to-r from-[#0F5C6E] via-[#6EE7F0] to-[#0F5C6E]" />

      <div className="p-4">
        <div className="flex items-center justify-between gap-3">
          <div className="flex min-w-0 items-center gap-3.5">
            <AnkitaOrb state={orbState} level={cadenceLevel} size="md" />
            <div className="min-w-0">
              <p className="text-xs font-semibold text-[#0F5C6E] dark:text-[#6EE7F0]">
                {statusLabel}
              </p>
              {heardText ? (
                <p className="mt-0.5 truncate text-sm font-medium text-[#141923] dark:text-[#E8EEF5]">
                  &ldquo;{heardText}&rdquo;
                </p>
              ) : (
                <p className="mt-0.5 truncate text-xs text-[#525C6E] dark:text-[#93A0B4]">
                  Go ahead, I&apos;m listening...
                </p>
              )}
            </div>
          </div>

          <button
            type="button"
            onClick={onDismiss}
            aria-label="Close voice assistant card"
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {previewReply && (
          <p className="mt-3 line-clamp-4 rounded-2xl border border-[#EDF0F4] bg-[#F6F7F9] px-3.5 py-2.5 text-xs leading-relaxed text-[#141923] dark:border-[#232C3A] dark:bg-[#0D1117] dark:text-[#E8EEF5]">
            {previewReply}
            {replyText.length > 260 ? "…" : ""}
          </p>
        )}

        <div className="mt-3 flex flex-wrap items-center justify-end gap-2">
          {phase === "speaking" && (
            <button
              type="button"
              onClick={onStopSpeaking}
              className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:text-[#E8EEF5]"
            >
              <Square className="h-3 w-3 fill-current" />
              <span>Stop</span>
            </button>
          )}
          <button
            type="button"
            onClick={onOpenLiveVoice}
            className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-3.5 text-xs font-semibold text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
          >
            <Phone className="h-3.5 w-3.5" />
            <span>Talk Live</span>
          </button>
        </div>
      </div>
    </div>
  );
}
