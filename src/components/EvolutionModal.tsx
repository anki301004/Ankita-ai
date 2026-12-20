import React, { useMemo, useState } from "react";
import {
  Brain,
  Check,
  Plus,
  RefreshCw,
  ShieldCheck,
  Sparkles,
  Square,
  Trash2,
  Volume2,
  X,
  Zap,
} from "lucide-react";
import type {
  EvolutionSnapshot,
  ImprovementProposal,
  LearnedRule,
  LearnedRuleCategory,
} from "../types";

export type EvolutionTab = "briefing" | "rules" | "upgrades";

interface EvolutionModalProps {
  initialTab?: EvolutionTab;
  autonomousMode: boolean;
  autoEvolveEnabled: boolean;
  isEvolving: boolean;
  evolveError: string | null;
  snapshot: EvolutionSnapshot | null;
  learnedRules: LearnedRule[];
  proposals: ImprovementProposal[];
  pendingRemindersCount: number;
  activeAlarmsCount: number;
  dueFlashcardsCount: number;
  weakTopicsCount: number;
  routinesCount: number;
  memoriesCount: number;
  userName?: string;
  onToggleAutonomous: (enabled: boolean) => void;
  onToggleAutoEvolve: (enabled: boolean) => void;
  onRunEvolution: () => void;
  onAddRule: (rule: string, category: LearnedRuleCategory, reason: string) => void;
  onToggleRule: (id: string) => void;
  onUpdateRule: (id: string, rule: string, category: LearnedRuleCategory) => void;
  onDeleteRule: (id: string) => void;
  onResetRules: () => void;
  onApplyProposal: (id: string) => void;
  onApplyAllProposals: () => void;
  onDismissProposal: (id: string) => void;
  onClose: () => void;
}

const RULE_CATEGORIES: LearnedRuleCategory[] = [
  "workflow",
  "style",
  "knowledge",
  "habit",
  "safety",
];

function formatTimeAgo(ts: number): string {
  const diff = Math.max(0, Date.now() - ts);
  const mins = Math.floor(diff / 60000);
  if (mins < 1) return "Just now";
  if (mins < 60) return `${mins}m ago`;
  const hrs = Math.floor(mins / 60);
  if (hrs < 24) return `${hrs}h ago`;
  const days = Math.floor(hrs / 24);
  return `${days}d ago`;
}

export function EvolutionModal({
  initialTab = "briefing",
  autonomousMode,
  autoEvolveEnabled,
  isEvolving,
  evolveError,
  snapshot,
  learnedRules,
  proposals,
  pendingRemindersCount,
  activeAlarmsCount,
  dueFlashcardsCount,
  weakTopicsCount,
  routinesCount,
  memoriesCount,
  userName,
  onToggleAutonomous,
  onToggleAutoEvolve,
  onRunEvolution,
  onAddRule,
  onToggleRule,
  onUpdateRule,
  onDeleteRule,
  onResetRules,
  onApplyProposal,
  onApplyAllProposals,
  onDismissProposal,
  onClose,
}: EvolutionModalProps) {
  const [tab, setTab] = useState<EvolutionTab>(initialTab);
  const [isSpeaking, setIsSpeaking] = useState(false);

  const [newRuleText, setNewRuleText] = useState("");
  const [newRuleCategory, setNewRuleCategory] = useState<LearnedRuleCategory>("workflow");
  const [editingRuleId, setEditingRuleId] = useState<string | null>(null);
  const [editingRuleText, setEditingRuleText] = useState("");
  const [editingRuleCategory, setEditingRuleCategory] =
    useState<LearnedRuleCategory>("workflow");
  const [confirmResetRules, setConfirmResetRules] = useState(false);

  const activeRuleCount = useMemo(
    () => learnedRules.filter((r) => r.enabled).length,
    [learnedRules]
  );

  const briefingText = useMemo(() => {
    const greetName = userName?.trim() ? ` ${userName.trim()}` : "";
    const parts: string[] = [
      `System ready${greetName}. Independent mode is ${autonomousMode ? "active" : "paused"}, with ${activeRuleCount} learned behavior ${activeRuleCount === 1 ? "rule" : "rules"}, ${memoriesCount} saved memories, and ${routinesCount} automation ${routinesCount === 1 ? "routine" : "routines"} loaded.`,
    ];
    const items: string[] = [];
    if (pendingRemindersCount > 0) {
      items.push(`${pendingRemindersCount} pending ${pendingRemindersCount === 1 ? "reminder" : "reminders"}`);
    }
    if (activeAlarmsCount > 0) {
      items.push(`${activeAlarmsCount} active ${activeAlarmsCount === 1 ? "alarm" : "alarms"}`);
    }
    if (dueFlashcardsCount > 0) {
      items.push(`${dueFlashcardsCount} flashcards due`);
    }
    if (weakTopicsCount > 0) {
      items.push(`${weakTopicsCount} weak ${weakTopicsCount === 1 ? "topic" : "topics"} to review`);
    }
    if (items.length > 0) {
      parts.push(`On your plate right now: ${items.join(", ")}.`);
    } else {
      parts.push("Everything on your schedule is clear right now.");
    }
    if (proposals.length > 0) {
      parts.push(`I have ${proposals.length} self-improvement ${proposals.length === 1 ? "upgrade" : "upgrades"} ready for your review.`);
    }
    if (snapshot?.nextFocus) {
      parts.push(`Recommended next focus: ${snapshot.nextFocus}`);
    }
    return parts.join(" ");
  }, [
    userName,
    autonomousMode,
    activeRuleCount,
    memoriesCount,
    routinesCount,
    pendingRemindersCount,
    activeAlarmsCount,
    dueFlashcardsCount,
    weakTopicsCount,
    proposals.length,
    snapshot?.nextFocus,
  ]);

  const handleToggleSpeak = () => {
    if (typeof window === "undefined" || !("speechSynthesis" in window)) return;
    if (isSpeaking) {
      window.speechSynthesis.cancel();
      setIsSpeaking(false);
      return;
    }
    try {
      window.speechSynthesis.cancel();
      const utter = new SpeechSynthesisUtterance(briefingText);
      utter.rate = 1.02;
      utter.onend = () => setIsSpeaking(false);
      utter.onerror = () => setIsSpeaking(false);
      setIsSpeaking(true);
      window.speechSynthesis.speak(utter);
    } catch {
      setIsSpeaking(false);
    }
  };

  const handleClose = () => {
    if (typeof window !== "undefined" && "speechSynthesis" in window) {
      window.speechSynthesis.cancel();
    }
    onClose();
  };

  const handleAddSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const clean = newRuleText.trim();
    if (!clean) return;
    onAddRule(clean, newRuleCategory, "Added manually by you");
    setNewRuleText("");
  };

  const handleSaveEdit = () => {
    if (!editingRuleId) return;
    const clean = editingRuleText.trim();
    if (!clean) return;
    onUpdateRule(editingRuleId, clean, editingRuleCategory);
    setEditingRuleId(null);
  };

  const displayScore =
    snapshot?.score ??
    Math.min(
      96,
      54 +
        activeRuleCount * 4 +
        Math.min(18, memoriesCount * 2) +
        Math.min(12, routinesCount * 3) +
        (autonomousMode ? 6 : 0)
    );

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/45 p-3 backdrop-blur-xs sm:p-5"
      role="dialog"
      aria-modal="true"
      aria-labelledby="evolution-modal-title"
    >
      <div className="ankita-sheet-in flex max-h-[88dvh] w-full max-w-2xl flex-col overflow-hidden rounded-3xl border border-[#DDE2E8] bg-white shadow-[0_24px_70px_-20px_rgba(7,25,33,0.45)] dark:border-[#283140] dark:bg-[#151B23]">
        {/* Header */}
        <div className="flex shrink-0 items-center justify-between border-b border-[#DDE2E8] px-5 py-4 dark:border-[#283140]">
          <div className="flex min-w-0 items-center gap-3">
            <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#132C34] dark:text-[#6EE7F0]">
              <Brain className="h-5 w-5" />
            </div>
            <div className="min-w-0">
              <h2
                id="evolution-modal-title"
                className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]"
              >
                Ankita Core
              </h2>
              <p className="truncate text-xs text-[#525C6E] dark:text-[#93A0B4]">
                Independent mode &amp; continuous self-improvement
              </p>
            </div>
          </div>

          <button
            type="button"
            onClick={handleClose}
            aria-label="Close Ankita Core"
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
          >
            <X className="h-5 w-5" />
          </button>
        </div>

        {/* Underline Tabs */}
        <div className="flex shrink-0 items-center gap-6 border-b border-[#DDE2E8] px-5 dark:border-[#283140]">
          {[
            { id: "briefing" as const, label: "Briefing" },
            { id: "rules" as const, label: `Learned Rules (${activeRuleCount})` },
            {
              id: "upgrades" as const,
              label:
                proposals.length > 0
                  ? `Upgrades (${proposals.length})`
                  : "Upgrades",
            },
          ].map((item) => {
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => setTab(item.id)}
                className={`relative py-3 text-sm font-medium whitespace-nowrap transition-colors ${
                  active
                    ? "text-[#0F5C6E] dark:text-[#38A3B8]"
                    : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
                }`}
              >
                {item.label}
                {active && (
                  <span className="absolute right-0 bottom-0 left-0 h-[2px] bg-[#0F5C6E] dark:bg-[#38A3B8]" />
                )}
              </button>
            );
          })}
        </div>

        {/* Body */}
        <div className="min-h-0 flex-1 overflow-y-auto px-5 py-4 subtle-scroll">
          {tab === "briefing" && (
            <div className="space-y-4">
              {/* Executive Daily Briefing Card */}
              <div className="rounded-2xl border border-[#DDE2E8] bg-[#F6F7F9] p-4 dark:border-[#283140] dark:bg-[#0D1117]">
                <div className="flex items-start justify-between gap-3">
                  <div>
                    <p className="text-xs font-semibold tracking-wide text-[#0F5C6E] uppercase dark:text-[#6EE7F0]">
                      Daily Briefing
                    </p>
                    <p className="mt-1.5 text-sm leading-relaxed text-[#141923] dark:text-[#E8EEF5]">
                      {briefingText}
                    </p>
                  </div>
                  <div className="shrink-0 text-right">
                    <span className="block font-display text-2xl font-bold tabular-nums text-[#0F5C6E] dark:text-[#6EE7F0]">
                      {displayScore}
                    </span>
                    <span className="text-[11px] text-[#525C6E] dark:text-[#93A0B4]">
                      readiness
                    </span>
                  </div>
                </div>

                <div className="mt-4 flex flex-wrap items-center gap-2">
                  <button
                    type="button"
                    onClick={() => {
                      onRunEvolution();
                      setTab("upgrades");
                    }}
                    disabled={isEvolving}
                    className="inline-flex min-h-[40px] items-center gap-2 rounded-xl bg-[#0F5C6E] px-4 text-xs font-semibold text-white transition-colors hover:bg-[#0B4654] disabled:opacity-60 dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  >
                    {isEvolving ? (
                      <RefreshCw className="h-3.5 w-3.5 animate-spin" />
                    ) : (
                      <Sparkles className="h-3.5 w-3.5" />
                    )}
                    <span>
                      {isEvolving ? "Analyzing & improving..." : "Run Self-Improvement"}
                    </span>
                  </button>

                  <button
                    type="button"
                    onClick={handleToggleSpeak}
                    className="inline-flex min-h-[40px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3.5 text-xs font-medium text-[#141923] hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                  >
                    {isSpeaking ? (
                      <>
                        <Square className="h-3 w-3 fill-current" />
                        <span>Stop</span>
                      </>
                    ) : (
                      <>
                        <Volume2 className="h-3.5 w-3.5" />
                        <span>Speak Briefing</span>
                      </>
                    )}
                  </button>
                </div>

                {evolveError && (
                  <p className="mt-3 rounded-xl border border-amber-300 bg-amber-50 px-3 py-2 text-xs text-amber-800 dark:border-amber-800 dark:bg-amber-950/40 dark:text-amber-300">
                    {evolveError}
                  </p>
                )}
              </div>

              {/* Autonomous Controls */}
              <div className="divide-y divide-[#DDE2E8] rounded-2xl border border-[#DDE2E8] bg-white dark:divide-[#283140] dark:border-[#283140] dark:bg-[#0D1117]">
                <div className="flex items-center justify-between gap-4 px-4 py-3.5">
                  <div className="min-w-0">
                    <p className="flex items-center gap-1.5 text-sm font-medium text-[#141923] dark:text-[#E8EEF5]">
                      <Zap className="h-4 w-4 shrink-0 text-[#0F5C6E] dark:text-[#38A3B8]" />
                      <span>Independent Mode (JARVIS)</span>
                    </p>
                    <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                      Thinks ahead, connects your memories, goals, reminders, and routines, and proactively prepares complete solutions.
                    </p>
                  </div>
                  <button
                    type="button"
                    role="switch"
                    aria-checked={autonomousMode}
                    onClick={() => onToggleAutonomous(!autonomousMode)}
                    className={`relative h-6 w-11 shrink-0 rounded-full transition-colors ${
                      autonomousMode
                        ? "bg-[#0F5C6E] dark:bg-[#38A3B8]"
                        : "bg-[#CBD3DD] dark:bg-[#2E3847]"
                    }`}
                  >
                    <span
                      className={`absolute top-0.5 left-0.5 h-5 w-5 rounded-full bg-white shadow transition-transform ${
                        autonomousMode ? "translate-x-5" : "translate-x-0"
                      }`}
                    />
                  </button>
                </div>

                <div className="flex items-center justify-between gap-4 px-4 py-3.5">
                  <div className="min-w-0">
                    <p className="flex items-center gap-1.5 text-sm font-medium text-[#141923] dark:text-[#E8EEF5]">
                      <RefreshCw className="h-4 w-4 shrink-0 text-[#0F5C6E] dark:text-[#38A3B8]" />
                      <span>Auto-Learn From Chats</span>
                    </p>
                    <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                      Automatically reflects every 10 new messages to spot smarter rules, memories, and workflow routines.
                    </p>
                  </div>
                  <button
                    type="button"
                    role="switch"
                    aria-checked={autoEvolveEnabled}
                    onClick={() => onToggleAutoEvolve(!autoEvolveEnabled)}
                    className={`relative h-6 w-11 shrink-0 rounded-full transition-colors ${
                      autoEvolveEnabled
                        ? "bg-[#0F5C6E] dark:bg-[#38A3B8]"
                        : "bg-[#CBD3DD] dark:bg-[#2E3847]"
                    }`}
                  >
                    <span
                      className={`absolute top-0.5 left-0.5 h-5 w-5 rounded-full bg-white shadow transition-transform ${
                        autoEvolveEnabled ? "translate-x-5" : "translate-x-0"
                      }`}
                    />
                  </button>
                </div>
              </div>

              {/* Latest Review Snapshot */}
              {snapshot && (
                <div className="rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#0D1117]">
                  <div className="flex items-center justify-between gap-2">
                    <p className="text-xs font-semibold text-[#141923] dark:text-[#E8EEF5]">
                      Last Self-Review ({snapshot.totalCycles}{" "}
                      {snapshot.totalCycles === 1 ? "cycle" : "cycles"})
                    </p>
                    <span className="text-[11px] text-[#525C6E] dark:text-[#93A0B4]">
                      {formatTimeAgo(snapshot.lastReviewedAt)}
                    </span>
                  </div>
                  <p className="mt-1.5 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                    {snapshot.summary}
                  </p>
                  {snapshot.strengths.length > 0 && (
                    <ul className="mt-2.5 space-y-1 text-xs text-[#141923] dark:text-[#E8EEF5]">
                      {snapshot.strengths.slice(0, 3).map((s, i) => (
                        <li key={i} className="flex items-start gap-1.5">
                          <Check className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[#0F5C6E] dark:text-[#38A3B8]" />
                          <span>{s}</span>
                        </li>
                      ))}
                    </ul>
                  )}
                </div>
              )}

              {/* Honest Transparency & Safety Guardrail */}
              <div className="flex items-start gap-2.5 rounded-2xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 py-3 text-xs text-[#525C6E] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4]">
                <ShieldCheck className="mt-0.5 h-4 w-4 shrink-0 text-[#0F5C6E] dark:text-[#38A3B8]" />
                <p className="leading-relaxed">
                  Everything Ankita learns is stored locally on your device—rules, memories, and routines. You can inspect, edit, pause, or reset any upgrade anytime. Ankita never alters system code or sends irreversible actions without your approval.
                </p>
              </div>
            </div>
          )}

          {tab === "rules" && (
            <div className="space-y-4">
              <form
                onSubmit={handleAddSubmit}
                className="flex flex-col gap-2 rounded-2xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 dark:border-[#283140] dark:bg-[#0D1117] sm:flex-row sm:items-center"
              >
                <input
                  type="text"
                  value={newRuleText}
                  onChange={(e) => setNewRuleText(e.target.value)}
                  placeholder="Teach Ankita a rule (e.g. Always give Python examples first)"
                  className="min-h-[40px] flex-1 rounded-xl border border-[#DDE2E8] bg-white px-3 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                />
                <div className="flex items-center gap-2">
                  <select
                    value={newRuleCategory}
                    onChange={(e) =>
                      setNewRuleCategory(e.target.value as LearnedRuleCategory)
                    }
                    aria-label="Rule category"
                    className="min-h-[40px] rounded-xl border border-[#DDE2E8] bg-white px-2.5 text-xs text-[#141923] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                  >
                    {RULE_CATEGORIES.map((c) => (
                      <option key={c} value={c}>
                        {c}
                      </option>
                    ))}
                  </select>
                  <button
                    type="submit"
                    disabled={!newRuleText.trim()}
                    className="inline-flex min-h-[40px] items-center gap-1 rounded-xl bg-[#0F5C6E] px-3.5 text-xs font-semibold text-white disabled:opacity-40 dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  >
                    <Plus className="h-3.5 w-3.5" />
                    <span>Add</span>
                  </button>
                </div>
              </form>

              {learnedRules.length === 0 ? (
                <div className="rounded-2xl border border-dashed border-[#DDE2E8] px-4 py-8 text-center dark:border-[#283140]">
                  <p className="text-sm font-medium text-[#141923] dark:text-[#E8EEF5]">
                    No learned rules yet
                  </p>
                  <p className="mt-1 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                    Add a custom rule above or run Self-Improvement from Briefing so Ankita learns how to serve you better.
                  </p>
                </div>
              ) : (
                <div className="space-y-2.5">
                  {learnedRules.map((item) => {
                    const isEditing = editingRuleId === item.id;
                    return (
                      <div
                        key={item.id}
                        className="rounded-2xl border border-[#DDE2E8] bg-white p-3.5 dark:border-[#283140] dark:bg-[#0D1117]"
                      >
                        {isEditing ? (
                          <div className="space-y-2">
                            <input
                              type="text"
                              value={editingRuleText}
                              onChange={(e) => setEditingRuleText(e.target.value)}
                              className="min-h-[38px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                            />
                            <div className="flex items-center justify-between gap-2">
                              <select
                                value={editingRuleCategory}
                                onChange={(e) =>
                                  setEditingRuleCategory(
                                    e.target.value as LearnedRuleCategory
                                  )
                                }
                                className="min-h-[34px] rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2 text-xs text-[#141923] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                              >
                                {RULE_CATEGORIES.map((c) => (
                                  <option key={c} value={c}>
                                    {c}
                                  </option>
                                ))}
                              </select>
                              <div className="flex items-center gap-2">
                                <button
                                  type="button"
                                  onClick={() => setEditingRuleId(null)}
                                  className="rounded-lg px-2.5 py-1.5 text-xs text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4]"
                                >
                                  Cancel
                                </button>
                                <button
                                  type="button"
                                  onClick={handleSaveEdit}
                                  className="rounded-lg bg-[#0F5C6E] px-3 py-1.5 text-xs font-semibold text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                                >
                                  Save
                                </button>
                              </div>
                            </div>
                          </div>
                        ) : (
                          <div className="flex items-start justify-between gap-3">
                            <div className="min-w-0 flex-1">
                              <p
                                className={`text-sm font-medium ${
                                  item.enabled
                                    ? "text-[#141923] dark:text-[#E8EEF5]"
                                    : "text-[#525C6E] line-through opacity-70 dark:text-[#93A0B4]"
                                }`}
                              >
                                {item.rule}
                              </p>
                              <p className="mt-1 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                                {item.category} · {item.reason}
                              </p>
                            </div>
                            <div className="flex shrink-0 items-center gap-1.5">
                              <button
                                type="button"
                                role="switch"
                                aria-checked={item.enabled}
                                aria-label={item.enabled ? "Pause rule" : "Enable rule"}
                                onClick={() => onToggleRule(item.id)}
                                className={`relative h-5 w-9 rounded-full transition-colors ${
                                  item.enabled
                                    ? "bg-[#0F5C6E] dark:bg-[#38A3B8]"
                                    : "bg-[#CBD3DD] dark:bg-[#2E3847]"
                                }`}
                              >
                                <span
                                  className={`absolute top-0.5 left-0.5 h-4 w-4 rounded-full bg-white shadow transition-transform ${
                                    item.enabled ? "translate-x-4" : "translate-x-0"
                                  }`}
                                />
                              </button>
                              <button
                                type="button"
                                onClick={() => {
                                  setEditingRuleId(item.id);
                                  setEditingRuleText(item.rule);
                                  setEditingRuleCategory(item.category);
                                }}
                                className="rounded-lg px-2 py-1 text-xs text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
                              >
                                Edit
                              </button>
                              <button
                                type="button"
                                onClick={() => onDeleteRule(item.id)}
                                aria-label="Delete rule"
                                className="flex h-7 w-7 items-center justify-center rounded-lg text-[#525C6E] hover:bg-red-50 hover:text-red-600 dark:text-[#93A0B4] dark:hover:bg-red-950/40 dark:hover:text-red-400"
                              >
                                <Trash2 className="h-3.5 w-3.5" />
                              </button>
                            </div>
                          </div>
                        )}
                      </div>
                    );
                  })}

                  <div className="flex justify-end pt-1">
                    {confirmResetRules ? (
                      <div className="flex items-center gap-2 text-xs">
                        <span className="text-red-600 dark:text-red-400">
                          Reset all learned rules?
                        </span>
                        <button
                          type="button"
                          onClick={() => {
                            onResetRules();
                            setConfirmResetRules(false);
                          }}
                          className="rounded-lg bg-red-600 px-2.5 py-1 font-semibold text-white"
                        >
                          Yes, reset
                        </button>
                        <button
                          type="button"
                          onClick={() => setConfirmResetRules(false)}
                          className="rounded-lg px-2 py-1 text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4]"
                        >
                          Cancel
                        </button>
                      </div>
                    ) : (
                      <button
                        type="button"
                        onClick={() => setConfirmResetRules(true)}
                        className="text-xs text-[#525C6E] hover:text-red-600 dark:text-[#93A0B4] dark:hover:text-red-400"
                      >
                        Reset all learned rules
                      </button>
                    )}
                  </div>
                </div>
              )}
            </div>
          )}

          {tab === "upgrades" && (
            <div className="space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
                  {isEvolving
                    ? "Reflecting on your recent chats, goals, and routines..."
                    : proposals.length > 0
                    ? `${proposals.length} proposed ${proposals.length === 1 ? "upgrade" : "upgrades"} ready to apply`
                    : "Run a self-improvement scan to discover new upgrades."}
                </p>

                <div className="flex items-center gap-2">
                  {proposals.length > 1 && (
                    <button
                      type="button"
                      onClick={onApplyAllProposals}
                      className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl border border-[#0F5C6E] px-3 text-xs font-semibold text-[#0F5C6E] hover:bg-[#E6F2F4] dark:border-[#38A3B8] dark:text-[#6EE7F0] dark:hover:bg-[#132C34]"
                    >
                      <Check className="h-3.5 w-3.5" />
                      <span>Apply All</span>
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={onRunEvolution}
                    disabled={isEvolving}
                    className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-3.5 text-xs font-semibold text-white hover:bg-[#0B4654] disabled:opacity-60 dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  >
                    {isEvolving ? (
                      <RefreshCw className="h-3.5 w-3.5 animate-spin" />
                    ) : (
                      <Sparkles className="h-3.5 w-3.5" />
                    )}
                    <span>{isEvolving ? "Scanning..." : "Scan & Improve"}</span>
                  </button>
                </div>
              </div>

              {evolveError && (
                <p className="rounded-xl border border-amber-300 bg-amber-50 px-3 py-2 text-xs text-amber-800 dark:border-amber-800 dark:bg-amber-950/40 dark:text-amber-300">
                  {evolveError}
                </p>
              )}

              {proposals.length === 0 ? (
                <div className="rounded-2xl border border-dashed border-[#DDE2E8] px-4 py-8 text-center dark:border-[#283140]">
                  <p className="text-sm font-medium text-[#141923] dark:text-[#E8EEF5]">
                    {isEvolving ? "Analyzing your workspace..." : "Everything is up to date"}
                  </p>
                  <p className="mt-1 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                    {isEvolving
                      ? "Ankita is checking your chats, memories, goals, and routines for high-impact upgrades."
                      : "Click Scan & Improve anytime to let Ankita find smarter rules, memories, and routines."}
                  </p>
                </div>
              ) : (
                <div className="space-y-2.5">
                  {proposals.map((prop) => (
                    <div
                      key={prop.id}
                      className="rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#0D1117]"
                    >
                      <div className="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
                        <div className="min-w-0">
                          <p className="text-[11px] font-semibold tracking-wide text-[#0F5C6E] uppercase dark:text-[#6EE7F0]">
                            {prop.kind === "rule"
                              ? "Behavior Rule"
                              : prop.kind === "memory"
                              ? "Long-Term Memory"
                              : "JARVIS Routine"}
                          </p>
                          <h3 className="mt-0.5 text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
                            {prop.title}
                          </h3>
                          <p className="mt-1 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                            {prop.detail}
                          </p>
                        </div>

                        <div className="flex shrink-0 items-center gap-2">
                          <button
                            type="button"
                            onClick={() => onDismissProposal(prop.id)}
                            className="min-h-[34px] rounded-xl px-3 text-xs text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
                          >
                            Dismiss
                          </button>
                          <button
                            type="button"
                            onClick={() => onApplyProposal(prop.id)}
                            className="inline-flex min-h-[34px] items-center gap-1 rounded-xl bg-[#0F5C6E] px-3.5 text-xs font-semibold text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                          >
                            <Check className="h-3.5 w-3.5" />
                            <span>Apply</span>
                          </button>
                        </div>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
