import React, { useEffect, useState } from "react";
import {
  ArrowRight,
  Battery,
  Brain,
  Copy,
  Cpu,
  FileText,
  HardDrive,
  MapPin,
  MessageCircle,
  Mic,
  Monitor,
  Play,
  RefreshCw,
  Shield,
  Smartphone,
  Sparkles,
  Wifi,
  Youtube,
  Zap,
} from "lucide-react";
import { AnkitaOrb } from "./AnkitaOrb";
import {
  collectRealDeviceMetrics,
  formatBytes,
  type RealDeviceMetrics,
} from "../lib/deviceMetrics";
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
  dueCardsCount: number;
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
  onToggleWakeWord: () => void;
  onRunAutomation: (routine: AutomationRoutine) => void;
}

function formatTimerShort(seconds: number): string {
  const m = Math.floor(seconds / 60);
  const s = seconds % 60;
  return `${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
}

export function DashboardView({
  profile,
  isStreaming,
  wakeModeActive,
  privateMode,
  autonomousMode,
  pendingReminders,
  activeAlarmsCount,
  memoriesCount,
  automations,
  proposalsCount,
  timerSeconds,
  timerRunning,
  bridgePairCode,
  bridgeOnline = false,
  lastBridgeAck,
  onCopyBridgeCode,
  onNavigate,
  onQuickCommand,
  onOpenVoice,
  onOpenEvolution,
  onToggleWakeWord,
  onRunAutomation,
}: DashboardViewProps) {
  const [commandInput, setCommandInput] = useState("");
  const [metrics, setMetrics] = useState<RealDeviceMetrics | null>(null);
  const [refreshing, setRefreshing] = useState(false);

  const loadMetrics = async () => {
    setRefreshing(true);
    try {
      const m = await collectRealDeviceMetrics();
      setMetrics(m);
    } finally {
      setRefreshing(false);
    }
  };

  useEffect(() => {
    void loadMetrics();
  }, []);

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const clean = commandInput.trim();
    if (!clean) return;
    setCommandInput("");
    onQuickCommand(clean);
    onNavigate("chat");
  };

  const orbState = isStreaming
    ? "thinking"
    : wakeModeActive
    ? "listening"
    : "idle";

  const quickActions: Array<{
    label: string;
    detail: string;
    icon: React.ComponentType<{ className?: string }>;
    action: () => void;
  }> = [
    {
      label: "Talk Live",
      detail: "Voice + live screen sight",
      icon: Mic,
      action: onOpenVoice,
    },
    {
      label: "Screen Vision",
      detail: "OCR, UI scan & guidance",
      icon: Monitor,
      action: () => onNavigate("vision"),
    },
    {
      label: "Phone & Apps",
      detail: "Call, SMS, alarms & rules",
      icon: Smartphone,
      action: () => onNavigate("tools"),
    },
    {
      label: "WhatsApp",
      detail: "Launch or message",
      icon: MessageCircle,
      action: () => onQuickCommand("open whatsapp"),
    },
    {
      label: "YouTube",
      detail: "Search & play videos",
      icon: Youtube,
      action: () => onQuickCommand("open youtube"),
    },
    {
      label: "Google Maps",
      detail: "Navigation & places",
      icon: MapPin,
      action: () => onQuickCommand("open maps"),
    },
    {
      label: "Docs & Web",
      detail: "PDF AI & live research",
      icon: FileText,
      action: () => onNavigate("docs"),
    },
    {
      label: "Master Report",
      detail: "Real device snapshot",
      icon: Zap,
      action: () => onNavigate("report"),
    },
    {
      label: "Security",
      detail: "Permissions & audit log",
      icon: Shield,
      action: () => onNavigate("security"),
    },
  ];

  const greetingName = profile.name.trim() || "there";
  const hour = new Date().getHours();
  const timeGreeting =
    hour < 12 ? "Good morning" : hour < 17 ? "Good afternoon" : "Good evening";

  return (
    <div className="h-full overflow-y-auto bg-[#F6F7F9] px-4 py-6 subtle-scroll dark:bg-[#05070D] sm:px-6 lg:px-8">
      <div className="mx-auto max-w-6xl space-y-5">
        {/* Voice-First Hero */}
        <section className="relative overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white p-6 dark:border-[#1E2940] dark:bg-[#0B101B] sm:p-7">
          <div className="pointer-events-none absolute -top-24 -right-24 h-72 w-72 rounded-full bg-cyan-500/10 blur-3xl dark:bg-cyan-500/12" />
          <div className="pointer-events-none absolute -bottom-24 -left-24 h-72 w-72 rounded-full bg-purple-500/10 blur-3xl dark:bg-purple-500/12" />

          <div className="relative flex flex-col items-center gap-6 lg:flex-row lg:items-center lg:justify-between">
            <div className="flex flex-col items-center gap-4 text-center lg:items-start lg:text-left">
              <div className="flex flex-wrap items-center justify-center gap-2 text-xs text-[#525C6E] dark:text-[#94A3B8] lg:justify-start">
                <span>{timeGreeting}, {greetingName}</span>
                <span aria-hidden="true">·</span>
                <span>{autonomousMode ? "Autonomous" : "Manual"}</span>
                {privateMode && (
                  <>
                    <span aria-hidden="true">·</span>
                    <span className="text-amber-600 dark:text-amber-400">Private Mode</span>
                  </>
                )}
              </div>

              <h1 className="font-display text-3xl font-semibold tracking-tight text-[#141923] dark:text-[#EDF2FA] sm:text-4xl">
                Hey{" "}
                <span className="bg-gradient-to-r from-[#0F5C6E] via-[#06B6D4] to-[#7C3AED] bg-clip-text text-transparent dark:from-[#22D3EE] dark:via-[#67E8F9] dark:to-[#C084FC]">
                  Ankita
                </span>
              </h1>

              <form
                onSubmit={handleSubmit}
                className="flex w-full max-w-xl items-center gap-2"
              >
                <input
                  type="text"
                  value={commandInput}
                  onChange={(e) => setCommandInput(e.target.value)}
                  placeholder='Ask or command: "call mom", "set alarm 6:30", "weather", "scroll"...'
                  className="min-h-[46px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-4 text-sm text-[#141923] placeholder:text-[#6B7689] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA] dark:placeholder:text-[#64748B] dark:focus:border-[#22D3EE]"
                />
                <button
                  type="submit"
                  className="inline-flex min-h-[46px] shrink-0 items-center gap-1.5 rounded-xl bg-gradient-to-r from-[#0F5C6E] to-[#0891B2] px-4 text-sm font-medium text-white transition-opacity hover:opacity-95 whitespace-nowrap dark:from-[#0891B2] dark:to-[#7C3AED]"
                >
                  <span>Go</span>
                  <ArrowRight className="h-4 w-4" />
                </button>
              </form>

              <div className="flex flex-wrap items-center justify-center gap-2 lg:justify-start">
                <button
                  type="button"
                  onClick={onOpenVoice}
                  className="inline-flex min-h-[40px] items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-4 text-xs font-semibold text-white transition-colors hover:bg-[#0B4654] whitespace-nowrap dark:bg-[#22D3EE] dark:text-[#05070D] dark:hover:bg-[#67E8F9]"
                >
                  <Mic className="h-3.5 w-3.5" />
                  <span>Talk Live</span>
                </button>
                <button
                  type="button"
                  onClick={onToggleWakeWord}
                  className="inline-flex min-h-[40px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3.5 text-xs font-medium text-[#141923] transition-colors hover:border-[#0F5C6E] whitespace-nowrap dark:border-[#1E2940] dark:bg-[#121A2B] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE]"
                >
                  <Sparkles className="h-3.5 w-3.5 text-[#7C3AED] dark:text-[#C084FC]" />
                  <span>{wakeModeActive ? 'Listening: "Ankita"' : 'Wake Word'}</span>
                </button>
                <button
                  type="button"
                  onClick={onOpenEvolution}
                  className="inline-flex min-h-[40px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3.5 text-xs font-medium text-[#141923] transition-colors hover:border-[#7C3AED] whitespace-nowrap dark:border-[#1E2940] dark:bg-[#121A2B] dark:text-[#EDF2FA] dark:hover:border-[#A855F7]"
                >
                  <Brain className="h-3.5 w-3.5 text-[#7C3AED] dark:text-[#C084FC]" />
                  <span>{proposalsCount > 0 ? `Core (${proposalsCount})` : "AI Core"}</span>
                </button>
              </div>
            </div>

            <button
              type="button"
              onClick={onOpenVoice}
              title="Tap to start Live Voice with Ankita"
              className="group shrink-0 rounded-full p-1 transition-transform hover:scale-[1.03] focus:outline-none"
            >
              <AnkitaOrb state={orbState} size="lg" showSpectrumBar />
            </button>
          </div>
        </section>

        {/* Android Live Phone Control Pairing Strip */}
        {bridgePairCode && (
          <section className="flex flex-col gap-3 rounded-2xl border border-[#DDE2E8] bg-white px-5 py-3.5 sm:flex-row sm:items-center sm:justify-between dark:border-[#1E2940] dark:bg-[#0B101B]">
            <div className="flex items-center gap-3 min-w-0">
              <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#121A2B] dark:text-[#22D3EE]">
                <Smartphone className="h-4 w-4" />
              </div>
              <div className="min-w-0">
                <p className="flex items-center gap-2 text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  <span
                    className={`h-2 w-2 rounded-full ${
                      bridgeOnline ? "bg-emerald-500" : "bg-amber-400"
                    }`}
                  />
                  <span>
                    {bridgeOnline
                      ? "Android Phone Connected"
                      : "Pair Android for Whole-Phone Control"}
                  </span>
                </p>
                <p className="truncate text-xs text-[#525C6E] dark:text-[#94A3B8]">
                  {lastBridgeAck?.message
                    ? `Last phone action: ${lastBridgeAck.message}`
                    : "Enter this code in Ankita Gesture Companion to control apps, taps, typing & settings by voice."}
                </p>
              </div>
            </div>
            <div className="flex shrink-0 items-center gap-2">
              <span className="rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 py-1.5 font-mono text-xs font-semibold tracking-wider text-[#0F5C6E] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#22D3EE]">
                {bridgePairCode}
              </span>
              {onCopyBridgeCode && (
                <button
                  type="button"
                  onClick={onCopyBridgeCode}
                  className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:bg-[#F6F7F9] dark:border-[#1E2940] dark:text-[#EDF2FA] dark:hover:bg-[#121A2B]"
                >
                  <Copy className="h-3.5 w-3.5" />
                  <span>Copy</span>
                </button>
              )}
            </div>
          </section>
        )}

        {/* Real Browser-Reported Device Snapshot */}
        <section>
          <div className="mb-2.5 flex items-center justify-between">
            <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
              Device Status
            </h2>
            <button
              type="button"
              onClick={() => void loadMetrics()}
              disabled={refreshing}
              aria-label="Refresh device metrics"
              className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-[#DDE2E8] bg-white text-[#525C6E] hover:text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
            >
              <RefreshCw className={`h-3.5 w-3.5 ${refreshing ? "animate-spin" : ""}`} />
            </button>
          </div>

          <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
            <div className="rounded-xl border border-[#DDE2E8] bg-white p-4 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <div className="flex items-center justify-between text-xs text-[#525C6E] dark:text-[#94A3B8]">
                <span>Battery</span>
                <Battery className="h-4 w-4 text-[#0F5C6E] dark:text-[#22D3EE]" />
              </div>
              <p className="mt-1.5 font-mono text-2xl font-semibold tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                {metrics?.battery.supported && metrics.battery.levelPercent !== null
                  ? `${metrics.battery.levelPercent}%`
                  : "N/A"}
              </p>
              <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#94A3B8]">
                {metrics?.battery.supported
                  ? metrics.battery.charging
                    ? "Charging"
                    : "On battery"
                  : "Unavailable in browser"}
              </p>
            </div>

            <div className="rounded-xl border border-[#DDE2E8] bg-white p-4 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <div className="flex items-center justify-between text-xs text-[#525C6E] dark:text-[#94A3B8]">
                <span>Storage</span>
                <HardDrive className="h-4 w-4 text-[#7C3AED] dark:text-[#C084FC]" />
              </div>
              <p className="mt-1.5 font-mono text-2xl font-semibold tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                {metrics?.storage.supported && metrics.storage.percentUsed !== null
                  ? `${metrics.storage.percentUsed}%`
                  : formatBytes(metrics?.storage.localStorageBytes ?? 0)}
              </p>
              <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#94A3B8]">
                {metrics?.storage.supported
                  ? `${formatBytes(metrics.storage.usageBytes)} / ${formatBytes(metrics.storage.quotaBytes)}`
                  : "Local storage bytes"}
              </p>
            </div>

            <div className="rounded-xl border border-[#DDE2E8] bg-white p-4 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <div className="flex items-center justify-between text-xs text-[#525C6E] dark:text-[#94A3B8]">
                <span>Memory / CPU</span>
                <Cpu className="h-4 w-4 text-[#0F5C6E] dark:text-[#22D3EE]" />
              </div>
              <p className="mt-1.5 font-mono text-2xl font-semibold tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                {metrics?.memoryGb !== null && metrics?.memoryGb !== undefined
                  ? `${metrics.memoryGb} GB`
                  : metrics?.cpuCores
                  ? `${metrics.cpuCores} cores`
                  : "N/A"}
              </p>
              <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#94A3B8]">
                {metrics?.cpuCores ? `${metrics.cpuCores} logical cores` : "Browser restricted"}
              </p>
            </div>

            <div className="rounded-xl border border-[#DDE2E8] bg-white p-4 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <div className="flex items-center justify-between text-xs text-[#525C6E] dark:text-[#94A3B8]">
                <span>Network</span>
                <Wifi className="h-4 w-4 text-emerald-600 dark:text-emerald-400" />
              </div>
              <p className="mt-1.5 font-mono text-2xl font-semibold tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                {metrics?.network.online ? "Online" : "Offline"}
              </p>
              <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#94A3B8]">
                {metrics?.network.effectiveType
                  ? `${metrics.network.effectiveType.toUpperCase()}${
                      metrics.network.downlinkMbps ? ` · ${metrics.network.downlinkMbps} Mbps` : ""
                    }`
                  : "Link quality unavailable"}
              </p>
            </div>
          </div>
        </section>

        {/* Quick Phone & Agent Actions */}
        <section>
          <div className="mb-2.5 flex items-center justify-between">
            <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
              Quick Actions
            </h2>
            <button
              type="button"
              onClick={() => onNavigate("agents")}
              className="text-xs font-medium text-[#0F5C6E] hover:underline dark:text-[#22D3EE]"
            >
              13-Agent Hub
            </button>
          </div>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {quickActions.map((item) => {
              const Icon = item.icon;
              return (
                <button
                  key={item.label}
                  type="button"
                  onClick={item.action}
                  className="group flex items-center justify-between rounded-xl border border-[#DDE2E8] bg-white p-3.5 text-left transition-colors hover:border-[#0F5C6E] dark:border-[#1E2940] dark:bg-[#0B101B] dark:hover:border-[#22D3EE]"
                >
                  <div className="flex items-center gap-3">
                    <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#121A2B] dark:text-[#22D3EE]">
                      <Icon className="h-4 w-4" />
                    </div>
                    <div>
                      <p className="text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                        {item.label}
                      </p>
                      <p className="text-xs text-[#525C6E] dark:text-[#94A3B8]">
                        {item.detail}
                      </p>
                    </div>
                  </div>
                  <ArrowRight className="h-4 w-4 text-[#525C6E] transition-transform group-hover:translate-x-0.5 dark:text-[#94A3B8] dark:group-hover:text-[#22D3EE]" />
                </button>
              );
            })}
          </div>
        </section>

        {/* Bottom 2-Column Activity: Live State & Automations */}
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
          <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
            <div className="flex items-center justify-between">
              <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Live State
              </h2>
              <button
                type="button"
                onClick={() => onNavigate("report")}
                className="text-xs font-medium text-[#0F5C6E] hover:underline dark:text-[#22D3EE]"
              >
                Full Report
              </button>
            </div>
            <dl className="mt-3 divide-y divide-[#EDF0F4] text-sm dark:divide-[#1E2940]">
              <div className="flex items-center justify-between py-2.5">
                <dt className="text-[#525C6E] dark:text-[#94A3B8]">Android Bridge</dt>
                <dd
                  className={`font-mono text-xs font-semibold ${
                    bridgeOnline ? "text-emerald-500" : "text-[#525C6E] dark:text-[#94A3B8]"
                  }`}
                >
                  {bridgeOnline ? "Connected" : "Web Only"}
                </dd>
              </div>
              <div className="flex items-center justify-between py-2.5">
                <dt className="text-[#525C6E] dark:text-[#94A3B8]">Pending reminders</dt>
                <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                  {pendingReminders.length}
                </dd>
              </div>
              <div className="flex items-center justify-between py-2.5">
                <dt className="text-[#525C6E] dark:text-[#94A3B8]">Active alarms</dt>
                <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                  {activeAlarmsCount}
                </dd>
              </div>
              <div className="flex items-center justify-between py-2.5">
                <dt className="text-[#525C6E] dark:text-[#94A3B8]">Saved memories</dt>
                <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                  {memoriesCount}
                </dd>
              </div>
              <div className="flex items-center justify-between py-2.5">
                <dt className="text-[#525C6E] dark:text-[#94A3B8]">Focus timer</dt>
                <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                  {timerSeconds > 0
                    ? `${formatTimerShort(timerSeconds)} (${timerRunning ? "running" : "paused"})`
                    : "Idle"}
                </dd>
              </div>
            </dl>
          </section>

          <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
            <div className="flex items-center justify-between">
              <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Quick Automations
              </h2>
              <button
                type="button"
                onClick={() => onNavigate("tools")}
                className="text-xs font-medium text-[#0F5C6E] hover:underline dark:text-[#22D3EE]"
              >
                Manage All
              </button>
            </div>
            <div className="mt-3 space-y-2.5">
              {automations.length === 0 ? (
                <p className="py-6 text-center text-xs text-[#525C6E] dark:text-[#94A3B8]">
                  No automations saved yet. Create IF/ELSE workflows in Phone &amp; Apps.
                </p>
              ) : (
                automations.slice(0, 4).map((routine) => (
                  <div
                    key={routine.id}
                    className="flex items-center justify-between gap-3 rounded-xl border border-[#EDF0F4] px-3.5 py-2.5 dark:border-[#1E2940]"
                  >
                    <div className="min-w-0">
                      <p className="truncate text-sm font-medium text-[#141923] dark:text-[#EDF2FA]">
                        {routine.name}
                      </p>
                      <p className="truncate text-xs text-[#525C6E] dark:text-[#94A3B8]">
                        {routine.steps.length} steps
                        {routine.paused ? " · Paused" : ""}
                        {routine.condition && routine.condition.field !== "always"
                          ? ` · IF ${routine.condition.field}`
                          : ""}
                      </p>
                    </div>
                    <button
                      type="button"
                      disabled={routine.paused}
                      onClick={() => onRunAutomation(routine)}
                      className="inline-flex min-h-[34px] shrink-0 items-center gap-1 rounded-lg bg-[#E6F2F4] px-3 text-xs font-medium text-[#0F5C6E] hover:bg-[#D5E9ED] disabled:opacity-45 dark:bg-[#121A2B] dark:text-[#22D3EE] dark:hover:bg-[#1A2640]"
                    >
                      <Play className="h-3 w-3" />
                      <span>Run</span>
                    </button>
                  </div>
                ))
              )}
            </div>
          </section>
        </div>
      </div>
    </div>
  );
}
