import React, { useRef, useState } from "react";
import { ArrowUp, Mic, Paperclip, Search } from "lucide-react";
import { AnkitaOrb } from "./AnkitaOrb";
import type {
  AutomationRoutine,
  NavTab,
  ReminderItem,
  StudentProfile,
} from "../types";

interface DashboardViewProps {
  profile: StudentProfile;
  isStreaming: boolean;
  wakeModeActive: boolean;
  privateMode: boolean;
  autonomousMode: boolean;
  pendingReminders: ReminderItem[];
  activeAlarmsCount: number;
  memoriesCount: number;
  automations: AutomationRoutine[];
  proposalsCount: number;
  timerSeconds: number;
  timerRunning: boolean;
  bridgePairCode?: string;
  bridgeOnline?: boolean;
  lastBridgeAck?: { status: string; message: string; at: number } | null;
  onCopyBridgeCode?: () => void;
  onNavigate: (tab: NavTab) => void;
  onQuickCommand: (command: string) => void;
  onOpenVoice: () => void;
  onOpenEvolution: () => void;
  onOpenCustomize?: () => void;
  onOpenImageGen?: () => void;
  activeGemName?: string | null;
  onToggleWakeWord: () => void;
  onRunAutomation: (routine: AutomationRoutine) => void;
}

export function DashboardView({
  profile,
  isStreaming,
  wakeModeActive,
  onNavigate,
  onQuickCommand,
  onOpenVoice,
}: DashboardViewProps) {
  const [commandInput, setCommandInput] = useState("");
  const [researchMode, setResearchMode] = useState(false);
  const inputRef = useRef<HTMLInputElement>(null);

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const clean = commandInput.trim();
    if (!clean) return;
    setCommandInput("");
    const cmd = researchMode && !clean.startsWith("@") ? `@Research ${clean}` : clean;
    setResearchMode(false);
    onQuickCommand(cmd);
    onNavigate("chat");
  };

  const orbState = isStreaming
    ? "thinking"
    : wakeModeActive
    ? "listening"
    : "idle";

  const greetingName = profile.name.trim() || "there";
  const hour = new Date().getHours();
  const timeGreeting =
    hour < 12 ? "Good morning" : hour < 17 ? "Good afternoon" : "Good evening";

  return (
    <div className="flex h-full flex-col items-center justify-center overflow-y-auto bg-[#F6F7F9] px-4 py-8 subtle-scroll dark:bg-[#05070D] sm:px-6">
      <div className="relative flex w-full max-w-xl flex-col items-center gap-7">
        {/* Soft ambient glow */}
        <div className="pointer-events-none absolute -top-20 left-1/2 h-64 w-64 -translate-x-1/2 rounded-full bg-cyan-500/10 blur-3xl dark:bg-cyan-500/15" />
        <div className="pointer-events-none absolute top-10 left-1/2 h-56 w-56 -translate-x-1/2 rounded-full bg-purple-500/10 blur-3xl dark:bg-purple-500/15" />

        {/* AI Orb & Greeting */}
        <div className="relative flex flex-col items-center gap-4 text-center">
          <button
            type="button"
            onClick={onOpenVoice}
            title="Start Talk Live"
            aria-label="Start Talk Live"
            className="rounded-full p-1 transition-transform hover:scale-[1.04] focus:outline-none"
          >
            <AnkitaOrb state={orbState} size="lg" />
          </button>

          <div>
            <p className="text-xs font-medium text-[#525C6E] dark:text-[#94A3B8]">
              {timeGreeting}, {greetingName}
            </p>
            <h1 className="mt-1 font-display text-3xl font-semibold tracking-tight text-[#141923] dark:text-[#EDF2FA] sm:text-4xl">
              Ask{" "}
              <span className="bg-gradient-to-r from-[#0F5C6E] via-[#06B6D4] to-[#7C3AED] bg-clip-text text-transparent dark:from-[#22D3EE] dark:via-[#67E8F9] dark:to-[#C084FC]">
                Ankita
              </span>
            </h1>
          </div>
        </div>

        {/* Clean AI Assistant Chat Box */}
        <form
          onSubmit={handleSubmit}
          className="relative flex w-full items-center gap-1.5 rounded-3xl border border-[#DDE2E8] bg-white p-2 shadow-[0_18px_50px_-20px_rgba(15,92,110,0.22)] transition-colors focus-within:border-[#0891B2] dark:border-[#1E2940] dark:bg-[#0B101B] dark:shadow-[0_24px_60px_-20px_rgba(34,211,238,0.2)] dark:focus-within:border-[#22D3EE]"
        >
          <button
            type="button"
            onClick={() => onQuickCommand("@Docs")}
            title="Attach PDF, document, or image in Chat"
            aria-label="Attach document or image"
            className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl text-[#525C6E] transition-colors hover:bg-[#F6F7F9] hover:text-[#141923] dark:text-[#94A3B8] dark:hover:bg-[#121A2B] dark:hover:text-[#EDF2FA]"
          >
            <Paperclip className="h-4 w-4" />
          </button>
          <button
            type="button"
            onClick={() => {
              setResearchMode((v) => !v);
              inputRef.current?.focus();
            }}
            title="Toggle Deep Research mode"
            aria-label="Toggle Deep Research mode"
            className={`flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl transition-colors ${
              researchMode
                ? "bg-[#E6F2F4] text-[#0891B2] dark:bg-[#22D3EE]/15 dark:text-[#22D3EE]"
                : "text-[#525C6E] hover:bg-[#F6F7F9] hover:text-[#141923] dark:text-[#94A3B8] dark:hover:bg-[#121A2B] dark:hover:text-[#EDF2FA]"
            }`}
          >
            <Search className="h-4 w-4" />
          </button>
          <input
            ref={inputRef}
            type="text"
            value={commandInput}
            onChange={(e) => setCommandInput(e.target.value)}
            placeholder={
              researchMode
                ? "Deep Research topic..."
                : "Message Ankita..."
            }
            className="min-h-[44px] min-w-0 flex-1 bg-transparent px-1.5 text-[15px] text-[#141923] placeholder:text-[#6B7689] focus:outline-none dark:text-[#EDF2FA] dark:placeholder:text-[#64748B]"
          />
          <button
            type="submit"
            disabled={!commandInput.trim()}
            aria-label="Send message"
            className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl bg-gradient-to-r from-[#0891B2] to-[#7C3AED] text-white transition-opacity hover:opacity-95 disabled:opacity-35"
          >
            <ArrowUp className="h-4 w-4" />
          </button>
        </form>

        {/* Single Primary Talk Live Button */}
        <button
          type="button"
          onClick={onOpenVoice}
          className="relative inline-flex min-h-[48px] items-center gap-2.5 rounded-full bg-[#0F5C6E] px-7 text-sm font-semibold text-white shadow-[0_12px_32px_-8px_rgba(34,211,238,0.4)] transition-transform hover:scale-[1.03] hover:opacity-95 dark:bg-gradient-to-r dark:from-[#22D3EE] dark:via-[#6366F1] dark:to-[#A855F7] dark:text-[#05070D]"
        >
          <Mic className="h-4 w-4" />
          <span>Talk Live</span>
        </button>
      </div>
    </div>
  );
}
