import React, { useState } from "react";
import {
  Check,
  Copy,
  Gem,
  Pencil,
  Play,
  Plus,
  RotateCcw,
  Sliders,
  Sparkles,
  Trash2,
  X,
} from "lucide-react";
import { DEFAULT_GEMS } from "../lib/gems";
import type {
  AppPreferences,
  CustomGem,
  CustomTone,
  ResponseStyle,
  StudentProfile,
} from "../types";

interface CustomizeModalProps {
  open: boolean;
  gems: CustomGem[];
  prefs: AppPreferences;
  profile: StudentProfile;
  onClose: () => void;
  onSaveGems: (gems: CustomGem[]) => void;
  onUpdatePrefs: (patch: Partial<AppPreferences>) => void;
  onUpdateProfile: (patch: Partial<StudentProfile>) => void;
  onTryGemPrompt: (gem: CustomGem) => void;
}

const ACCENT_STYLES: Record<
  CustomGem["accent"],
  { chip: string; border: string; dot: string }
> = {
  cyan: {
    chip: "bg-[#22D3EE]/15 text-[#0891B2] dark:text-[#22D3EE]",
    border: "border-[#0891B2]/50 dark:border-[#22D3EE]/50",
    dot: "bg-[#22D3EE]",
  },
  purple: {
    chip: "bg-[#A855F7]/15 text-[#7E22CE] dark:text-[#C084FC]",
    border: "border-[#7E22CE]/50 dark:border-[#A855F7]/50",
    dot: "bg-[#A855F7]",
  },
  emerald: {
    chip: "bg-emerald-500/15 text-emerald-700 dark:text-emerald-400",
    border: "border-emerald-500/50",
    dot: "bg-emerald-500",
  },
  amber: {
    chip: "bg-amber-500/15 text-amber-700 dark:text-amber-400",
    border: "border-amber-500/50",
    dot: "bg-amber-500",
  },
  rose: {
    chip: "bg-rose-500/15 text-rose-700 dark:text-rose-400",
    border: "border-rose-500/50",
    dot: "bg-rose-500",
  },
};

const TONE_OPTIONS: Array<{ id: CustomTone; label: string; hint: string }> = [
  { id: "balanced", label: "Balanced", hint: "Clear & natural" },
  { id: "direct", label: "Direct", hint: "Zero fluff, answer first" },
  { id: "friendly", label: "Friendly", hint: "Warm & encouraging" },
  { id: "teacher", label: "Teacher", hint: "Step-by-step mentor" },
  { id: "formal", label: "Formal", hint: "Polished executive" },
  { id: "hinglish", label: "Hinglish", hint: "Easy everyday mix" },
];

const INSTRUCTION_SNIPPETS = [
  "Always keep answers short and bulleted.",
  "Explain technical topics simply with Indian examples.",
  "Reply in easy Hinglish unless I ask in pure English.",
  "Give code or action steps first, theory after.",
  "Challenge weak ideas honestly instead of just agreeing.",
];

const EMPTY_FORM: Omit<CustomGem, "id" | "createdAt"> = {
  name: "",
  description: "",
  instructions: "",
  starterPrompt: "",
  accent: "cyan",
  responseStyle: "balanced",
};

export function CustomizeModal({
  open,
  gems,
  prefs,
  profile,
  onClose,
  onSaveGems,
  onUpdatePrefs,
  onUpdateProfile,
  onTryGemPrompt,
}: CustomizeModalProps) {
  const [tab, setTab] = useState<"gems" | "instructions">("gems");
  const [editingId, setEditingId] = useState<string | null>(null);
  const [showForm, setShowForm] = useState(false);
  const [form, setForm] = useState<Omit<CustomGem, "id" | "createdAt">>(EMPTY_FORM);

  if (!open) return null;

  const activeGemId = prefs.activeGemId || null;

  const startCreate = () => {
    setEditingId(null);
    setForm(EMPTY_FORM);
    setShowForm(true);
  };

  const startEdit = (gem: CustomGem) => {
    setEditingId(gem.id);
    setForm({
      name: gem.name,
      description: gem.description,
      instructions: gem.instructions,
      starterPrompt: gem.starterPrompt,
      accent: gem.accent,
      responseStyle: gem.responseStyle,
    });
    setShowForm(true);
  };

  const saveForm = (e: React.FormEvent) => {
    e.preventDefault();
    const cleanName = form.name.trim();
    const cleanInst = form.instructions.trim();
    if (!cleanName || !cleanInst) return;

    if (editingId) {
      onSaveGems(
        gems.map((g) =>
          g.id === editingId
            ? {
                ...g,
                name: cleanName,
                description: form.description.trim() || "Custom AI persona",
                instructions: cleanInst,
                starterPrompt: form.starterPrompt.trim(),
                accent: form.accent,
                responseStyle: form.responseStyle,
              }
            : g
        )
      );
    } else {
      const created: CustomGem = {
        id: `gem-${Date.now()}`,
        name: cleanName,
        description: form.description.trim() || "Custom AI persona",
        instructions: cleanInst,
        starterPrompt: form.starterPrompt.trim(),
        accent: form.accent,
        responseStyle: form.responseStyle,
        createdAt: Date.now(),
      };
      onSaveGems([created, ...gems]);
      onUpdatePrefs({ activeGemId: created.id, responseStyle: created.responseStyle });
    }
    setShowForm(false);
    setEditingId(null);
  };

  const duplicateGem = (gem: CustomGem) => {
    const copy: CustomGem = {
      ...gem,
      id: `gem-${Date.now()}`,
      name: `${gem.name} Copy`,
      isPreset: false,
      createdAt: Date.now(),
    };
    onSaveGems([copy, ...gems]);
  };

  const deleteGem = (id: string) => {
    onSaveGems(gems.filter((g) => g.id !== id));
    if (activeGemId === id) {
      onUpdatePrefs({ activeGemId: null });
    }
  };

  const appendSnippet = (snippet: string) => {
    const current = (prefs.customInstructions || "").trim();
    if (current.includes(snippet)) return;
    onUpdatePrefs({
      customInstructions: current ? `${current}\n- ${snippet}` : `- ${snippet}`,
    });
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label="Customize Ankita AI"
      className="fixed inset-0 z-[75] flex items-center justify-center bg-black/70 p-3 sm:p-5"
    >
      <div className="flex max-h-[90vh] w-full max-w-3xl flex-col overflow-hidden rounded-3xl border border-[#DDE2E8] bg-white shadow-2xl dark:border-[#1E2940] dark:bg-[#0B101B]">
        {/* Glowing Gemini header rim */}
        <div className="h-[3px] w-full bg-gradient-to-r from-[#22D3EE] via-[#A855F7] to-[#3B82F6]" />

        {/* Header */}
        <div className="flex items-center justify-between border-b border-[#EDF0F4] px-5 py-4 dark:border-[#1E2940]">
          <div className="flex items-center gap-3">
            <div className="flex h-9 w-9 items-center justify-center rounded-xl bg-gradient-to-br from-[#22D3EE]/20 to-[#A855F7]/20 text-[#0F5C6E] dark:text-[#22D3EE]">
              <Sparkles className="h-4.5 w-4.5" />
            </div>
            <div>
              <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Customize Ankita
              </h2>
              <p className="text-xs text-[#525C6E] dark:text-[#94A3B8]">
                Custom Gems, tone & global instructions for both Chat and Talk Live
              </p>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close customize panel"
            className="flex h-9 w-9 items-center justify-center rounded-xl text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {/* Tabs */}
        <div className="flex items-center gap-2 border-b border-[#EDF0F4] px-5 py-2.5 dark:border-[#1E2940]">
          <button
            type="button"
            onClick={() => setTab("gems")}
            className={`inline-flex items-center gap-1.5 rounded-xl px-3.5 py-2 text-xs font-semibold transition-colors ${
              tab === "gems"
                ? "bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#121A2B] dark:text-[#22D3EE]"
                : "text-[#525C6E] hover:bg-[#F6F7F9] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]/60"
            }`}
          >
            <Gem className="h-3.5 w-3.5" />
            <span>Custom Gems ({gems.length})</span>
          </button>
          <button
            type="button"
            onClick={() => setTab("instructions")}
            className={`inline-flex items-center gap-1.5 rounded-xl px-3.5 py-2 text-xs font-semibold transition-colors ${
              tab === "instructions"
                ? "bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#121A2B] dark:text-[#22D3EE]"
                : "text-[#525C6E] hover:bg-[#F6F7F9] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]/60"
            }`}
          >
            <Sliders className="h-3.5 w-3.5" />
            <span>Instructions & Style</span>
          </button>
          {activeGemId && (
            <button
              type="button"
              onClick={() => onUpdatePrefs({ activeGemId: null })}
              className="ml-auto inline-flex items-center gap-1 rounded-xl border border-[#DDE2E8] px-2.5 py-1.5 text-[11px] font-medium text-[#525C6E] hover:text-[#141923] dark:border-[#1E2940] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
            >
              <RotateCcw className="h-3 w-3" />
              <span>Use Default AI</span>
            </button>
          )}
        </div>

        {/* Body */}
        <div className="flex-1 overflow-y-auto p-5 subtle-scroll">
          {tab === "gems" ? (
            <div className="space-y-4">
              {showForm ? (
                <form
                  onSubmit={saveForm}
                  className="space-y-3 rounded-2xl border border-[#DDE2E8] bg-[#F8FAFC] p-4 dark:border-[#1E2940] dark:bg-[#05070D]"
                >
                  <div className="flex items-center justify-between">
                    <h3 className="text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                      {editingId ? "Edit Custom Gem" : "Create New Gem"}
                    </h3>
                    <button
                      type="button"
                      onClick={() => setShowForm(false)}
                      className="text-xs text-[#525C6E] hover:underline dark:text-[#94A3B8]"
                    >
                      Cancel
                    </button>
                  </div>
                  <div className="grid gap-3 sm:grid-cols-2">
                    <input
                      type="text"
                      required
                      value={form.name}
                      onChange={(e) => setForm((f) => ({ ...f, name: e.target.value }))}
                      placeholder="Gem name (e.g. Exam Mentor)"
                      className="rounded-xl border border-[#DDE2E8] bg-white px-3 py-2 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
                    />
                    <input
                      type="text"
                      value={form.description}
                      onChange={(e) => setForm((f) => ({ ...f, description: e.target.value }))}
                      placeholder="Short description"
                      className="rounded-xl border border-[#DDE2E8] bg-white px-3 py-2 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
                    />
                  </div>
                  <textarea
                    required
                    rows={4}
                    value={form.instructions}
                    onChange={(e) => setForm((f) => ({ ...f, instructions: e.target.value }))}
                    placeholder="Instructions: Tell this Gem who it is, how it should think, what format to reply in, and what rules to follow..."
                    className="w-full rounded-xl border border-[#DDE2E8] bg-white px-3 py-2 text-xs leading-relaxed text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
                  />
                  <input
                    type="text"
                    value={form.starterPrompt}
                    onChange={(e) => setForm((f) => ({ ...f, starterPrompt: e.target.value }))}
                    placeholder="Optional starter prompt (for 'Try in Chat')"
                    className="w-full rounded-xl border border-[#DDE2E8] bg-white px-3 py-2 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
                  />
                  <div className="flex flex-wrap items-center justify-between gap-3 pt-1">
                    <div className="flex items-center gap-2">
                      {(["cyan", "purple", "emerald", "amber", "rose"] as const).map((color) => (
                        <button
                          key={color}
                          type="button"
                          onClick={() => setForm((f) => ({ ...f, accent: color }))}
                          aria-label={`Accent ${color}`}
                          className={`h-6 w-6 rounded-full ${ACCENT_STYLES[color].dot} ${
                            form.accent === color
                              ? "ring-2 ring-offset-2 ring-[#141923] dark:ring-white dark:ring-offset-[#05070D]"
                              : "opacity-60 hover:opacity-100"
                          }`}
                        />
                      ))}
                    </div>
                    <select
                      value={form.responseStyle}
                      onChange={(e) =>
                        setForm((f) => ({
                          ...f,
                          responseStyle: e.target.value as ResponseStyle,
                        }))
                      }
                      className="rounded-xl border border-[#DDE2E8] bg-white px-3 py-1.5 text-xs text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
                    >
                      <option value="balanced">Balanced style</option>
                      <option value="concise">Concise style</option>
                      <option value="detailed">Detailed style</option>
                      <option value="hinglish">Hinglish style</option>
                    </select>
                    <button
                      type="submit"
                      className="inline-flex items-center gap-1.5 rounded-xl bg-gradient-to-r from-[#0891B2] to-[#7C3AED] px-4 py-2 text-xs font-semibold text-white hover:opacity-90"
                    >
                      <Check className="h-3.5 w-3.5" />
                      <span>{editingId ? "Save Changes" : "Create Gem"}</span>
                    </button>
                  </div>
                </form>
              ) : (
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <p className="text-xs text-[#525C6E] dark:text-[#94A3B8]">
                    Select a Gem to switch Ankita&apos;s persona across Chat & Talk Live.
                  </p>
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      onClick={() => onSaveGems(DEFAULT_GEMS)}
                      className="rounded-xl border border-[#DDE2E8] px-3 py-1.5 text-[11px] font-medium text-[#525C6E] hover:bg-[#F6F7F9] dark:border-[#1E2940] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
                    >
                      Restore Presets
                    </button>
                    <button
                      type="button"
                      onClick={startCreate}
                      className="inline-flex items-center gap-1.5 rounded-xl bg-gradient-to-r from-[#0891B2] to-[#7C3AED] px-3.5 py-2 text-xs font-semibold text-white hover:opacity-90"
                    >
                      <Plus className="h-3.5 w-3.5" />
                      <span>New Gem</span>
                    </button>
                  </div>
                </div>
              )}

              <div className="grid gap-3 sm:grid-cols-2">
                {gems.map((gem) => {
                  const isActive = activeGemId === gem.id;
                  const style = ACCENT_STYLES[gem.accent] || ACCENT_STYLES.cyan;
                  return (
                    <div
                      key={gem.id}
                      className={`flex flex-col justify-between rounded-2xl border p-4 transition-colors ${
                        isActive
                          ? `${style.border} bg-[#F8FAFC] dark:bg-[#121A2B]/80`
                          : "border-[#DDE2E8] bg-white dark:border-[#1E2940] dark:bg-[#05070D]/60"
                      }`}
                    >
                      <div>
                        <div className="flex items-start justify-between gap-2">
                          <div className="flex items-center gap-2">
                            <span className={`h-2.5 w-2.5 rounded-full ${style.dot}`} />
                            <h3 className="text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                              {gem.name}
                            </h3>
                          </div>
                          {isActive && (
                            <span className={`rounded-md px-2 py-0.5 text-[10px] font-semibold ${style.chip}`}>
                              Active
                            </span>
                          )}
                        </div>
                        <p className="mt-1 text-xs text-[#525C6E] dark:text-[#94A3B8]">
                          {gem.description}
                        </p>
                        <p className="mt-2 line-clamp-2 text-[11px] leading-relaxed text-[#64748B] dark:text-[#7C8BA1]">
                          {gem.instructions}
                        </p>
                      </div>

                      <div className="mt-3 flex flex-wrap items-center gap-1.5 pt-2 border-t border-[#EDF0F4] dark:border-[#1E2940]">
                        <button
                          type="button"
                          onClick={() =>
                            onUpdatePrefs({
                              activeGemId: isActive ? null : gem.id,
                              responseStyle: isActive ? prefs.responseStyle : gem.responseStyle,
                            })
                          }
                          className={`rounded-lg px-2.5 py-1 text-[11px] font-semibold transition-colors ${
                            isActive
                              ? "border border-[#DDE2E8] text-[#525C6E] dark:border-[#1E2940] dark:text-[#CBD5E1]"
                              : "bg-[#0F5C6E] text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                          }`}
                        >
                          {isActive ? "Deactivate" : "Activate"}
                        </button>
                        {gem.starterPrompt && (
                          <button
                            type="button"
                            onClick={() => {
                              onTryGemPrompt(gem);
                              onClose();
                            }}
                            className="inline-flex items-center gap-1 rounded-lg border border-[#DDE2E8] px-2.5 py-1 text-[11px] font-medium text-[#141923] hover:bg-[#F6F7F9] dark:border-[#1E2940] dark:text-[#EDF2FA] dark:hover:bg-[#121A2B]"
                          >
                            <Play className="h-2.5 w-2.5" />
                            <span>Try</span>
                          </button>
                        )}
                        <div className="ml-auto flex items-center gap-0.5">
                          <button
                            type="button"
                            onClick={() => startEdit(gem)}
                            aria-label={`Edit ${gem.name}`}
                            className="flex h-7 w-7 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
                          >
                            <Pencil className="h-3.5 w-3.5" />
                          </button>
                          <button
                            type="button"
                            onClick={() => duplicateGem(gem)}
                            aria-label={`Duplicate ${gem.name}`}
                            className="flex h-7 w-7 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
                          >
                            <Copy className="h-3.5 w-3.5" />
                          </button>
                          <button
                            type="button"
                            onClick={() => deleteGem(gem.id)}
                            aria-label={`Delete ${gem.name}`}
                            className="flex h-7 w-7 items-center justify-center rounded-lg text-rose-500 hover:bg-rose-500/10"
                          >
                            <Trash2 className="h-3.5 w-3.5" />
                          </button>
                        </div>
                      </div>
                    </div>
                  );
                })}
              </div>
            </div>
          ) : (
            <div className="space-y-5">
              <div>
                <div className="mb-1.5 flex items-center justify-between">
                  <label className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                    Global Custom Instructions
                  </label>
                  <span className="text-[10px] text-[#525C6E] dark:text-[#94A3B8]">
                    {(prefs.customInstructions || "").length}/1500
                  </span>
                </div>
                <textarea
                  rows={5}
                  maxLength={1500}
                  value={prefs.customInstructions || ""}
                  onChange={(e) => onUpdatePrefs({ customInstructions: e.target.value })}
                  placeholder="Tell Ankita how to always respond to you (style, formatting, goals, what to avoid)..."
                  className="w-full rounded-2xl border border-[#DDE2E8] bg-[#F8FAFC] px-3.5 py-2.5 text-xs leading-relaxed text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
                />
                <div className="mt-2 flex flex-wrap gap-1.5">
                  {INSTRUCTION_SNIPPETS.map((s) => (
                    <button
                      key={s}
                      type="button"
                      onClick={() => appendSnippet(s)}
                      className="rounded-lg border border-[#DDE2E8] bg-white px-2.5 py-1 text-[11px] text-[#525C6E] hover:border-[#0F5C6E]/50 hover:text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                    >
                      + {s}
                    </button>
                  ))}
                </div>
              </div>

              <div>
                <p className="mb-2 text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Default Tone
                </p>
                <div className="grid grid-cols-2 gap-2 sm:grid-cols-3">
                  {TONE_OPTIONS.map((opt) => {
                    const selected = (prefs.customTone || "balanced") === opt.id;
                    return (
                      <button
                        key={opt.id}
                        type="button"
                        onClick={() => onUpdatePrefs({ customTone: opt.id })}
                        className={`rounded-xl border px-3 py-2 text-left transition-colors ${
                          selected
                            ? "border-[#0F5C6E] bg-[#E6F2F4] dark:border-[#22D3EE] dark:bg-[#121A2B]"
                            : "border-[#DDE2E8] bg-white hover:bg-[#F6F7F9] dark:border-[#1E2940] dark:bg-[#05070D] dark:hover:bg-[#121A2B]/60"
                        }`}
                      >
                        <p className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                          {opt.label}
                        </p>
                        <p className="text-[10px] text-[#525C6E] dark:text-[#94A3B8]">
                          {opt.hint}
                        </p>
                      </button>
                    );
                  })}
                </div>
              </div>

              <div className="grid gap-3 sm:grid-cols-2">
                <div>
                  <label className="mb-1.5 block text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                    Default Response Length
                  </label>
                  <select
                    value={prefs.responseStyle || "balanced"}
                    onChange={(e) =>
                      onUpdatePrefs({ responseStyle: e.target.value as ResponseStyle })
                    }
                    className="w-full rounded-xl border border-[#DDE2E8] bg-white px-3 py-2 text-xs text-[#141923] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
                  >
                    <option value="balanced">Balanced</option>
                    <option value="concise">Short & Crisp</option>
                    <option value="detailed">Detailed & Thorough</option>
                    <option value="hinglish">Easy Hinglish</option>
                  </select>
                </div>
                <div>
                  <label className="mb-1.5 block text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                    Default Language
                  </label>
                  <select
                    value={profile.language}
                    onChange={(e) =>
                      onUpdateProfile({
                        language: e.target.value as StudentProfile["language"],
                      })
                    }
                    className="w-full rounded-xl border border-[#DDE2E8] bg-white px-3 py-2 text-xs text-[#141923] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
                  >
                    <option value="auto">Auto-match my language</option>
                    <option value="english">English</option>
                    <option value="hindi">Hindi</option>
                    <option value="hinglish">Hinglish</option>
                  </select>
                </div>
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
