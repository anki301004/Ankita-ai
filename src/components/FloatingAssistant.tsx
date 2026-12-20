import React, { useState } from "react";
import { ArrowUp, Maximize2, Mic, X } from "lucide-react";
import { AnkitaOrb } from "./AnkitaOrb";

interface FloatingAssistantProps {
  isStreaming: boolean;
  lastReply?: string;
  onSend: (text: string) => void;
  onOpenVoice: () => void;
  onOpenFullChat: () => void;
}

export function FloatingAssistant({
  isStreaming,
  lastReply,
  onSend,
  onOpenVoice,
  onOpenFullChat,
}: FloatingAssistantProps) {
  const [open, setOpen] = useState(false);
  const [draft, setDraft] = useState("");

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const clean = draft.trim();
    if (!clean) return;
    setDraft("");
    onSend(clean);
  };

  return (
    <div className="fixed right-4 bottom-[72px] z-40 flex flex-col items-end gap-3 md:right-6 md:bottom-6">
      {open && (
        <div
          role="dialog"
          aria-label="Ankita mini chat"
          className="ankita-sheet-in w-[320px] max-w-[calc(100vw-2rem)] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white shadow-2xl dark:border-[#1E2940] dark:bg-[#0B101B]"
        >
          <div className="flex items-center justify-between border-b border-[#EDF0F4] px-3.5 py-2.5 dark:border-[#1E2940]">
            <div className="flex items-center gap-2">
              <AnkitaOrb state={isStreaming ? "thinking" : "idle"} size="xs" />
              <div>
                <p className="font-display text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Ankita Mini
                </p>
                <p className="text-[10px] text-[#525C6E] dark:text-[#94A3B8]">
                  {isStreaming ? "Working..." : "Ready anywhere"}
                </p>
              </div>
            </div>
            <div className="flex items-center gap-1">
              <button
                type="button"
                onClick={() => {
                  setOpen(false);
                  onOpenFullChat();
                }}
                aria-label="Expand to full chat"
                className="flex h-7 w-7 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
              >
                <Maximize2 className="h-3.5 w-3.5" />
              </button>
              <button
                type="button"
                onClick={() => setOpen(false)}
                aria-label="Close mini chat"
                className="flex h-7 w-7 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
          </div>

          <div className="max-h-40 overflow-y-auto px-3.5 py-3 text-xs leading-relaxed text-[#525C6E] subtle-scroll dark:text-[#CBD5E1]">
            {lastReply ? (
              <p className="line-clamp-5">{lastReply.replace(/[#*_`>]/g, "")}</p>
            ) : (
              <p>Type a quick command, question, or tap the mic for Live Voice.</p>
            )}
          </div>

          <form
            onSubmit={handleSubmit}
            className="flex items-center gap-1.5 border-t border-[#EDF0F4] p-2.5 dark:border-[#1E2940]"
          >
            <button
              type="button"
              onClick={() => {
                setOpen(false);
                onOpenVoice();
              }}
              aria-label="Open Live Voice"
              className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#121A2B] dark:text-[#22D3EE]"
            >
              <Mic className="h-4 w-4" />
            </button>
            <input
              type="text"
              value={draft}
              onChange={(e) => setDraft(e.target.value)}
              placeholder="Ask or command..."
              className="min-h-[36px] min-w-0 flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
            />
            <button
              type="submit"
              disabled={!draft.trim()}
              aria-label="Send mini command"
              className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-gradient-to-r from-[#0891B2] to-[#7C3AED] text-white disabled:opacity-40"
            >
              <ArrowUp className="h-4 w-4" />
            </button>
          </form>
        </div>
      )}

      <button
        type="button"
        onClick={() => setOpen((o) => !o)}
        aria-label={open ? "Close floating Ankita assistant" : "Open floating Ankita assistant"}
        title="Ankita Mini Chat"
        className="flex h-14 w-14 items-center justify-center rounded-full border border-white/20 bg-[#05070D] shadow-[0_12px_32px_-6px_rgba(34,211,238,0.45)] transition-transform hover:scale-105"
      >
        <AnkitaOrb state={isStreaming ? "thinking" : "idle"} size="sm" />
      </button>
    </div>
  );
}
