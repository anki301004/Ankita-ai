import React, { useMemo, useState } from "react";
import {
  ExternalLink,
  Pause,
  Play,
  Plus,
  RotateCcw,
  Send,
  Trash2,
  X,
} from "lucide-react";
import type {
  AppConnector,
  AutomationCondition,
  AutomationRoutine,
  AutomationStep,
  AutomationStepKind,
  QuickContact,
} from "../types";

interface AutomationsViewProps {
  apps: AppConnector[];
  automations: AutomationRoutine[];
  contacts: QuickContact[];
  autoOpenApps: boolean;
  onToggleAutoOpenApps: (enabled: boolean) => void;
  onRunAutomation: (routine: AutomationRoutine) => void;
  onTogglePauseAutomation?: (id: string) => void;
  onAddAutomation: (routine: AutomationRoutine) => void;
  onDeleteAutomation: (id: string) => void;
  onAddApp: (app: AppConnector) => void;
  onDeleteApp: (id: string) => void;
  onNotify: (msg: string) => void;
}

const APP_CATEGORIES: Array<"All" | AppConnector["category"]> = [
  "All",
  "Communication",
  "Google Apps",
  "Study & Media",
  "Custom",
];

const STEP_KIND_META: Record<
  AutomationStepKind,
  {
    label: string;
    valuePlaceholder: string;
    extraPlaceholder?: string;
    defaultValue: string;
  }
> = {
  start_timer: {
    label: "Start focus timer (mins)",
    valuePlaceholder: "25",
    defaultValue: "25",
  },
  set_alarm: {
    label: "Set daily alarm (HH:MM)",
    valuePlaceholder: "06:00",
    extraPlaceholder: "Alarm label (optional)",
    defaultValue: "06:00",
  },
  add_reminder: {
    label: "Add reminder",
    valuePlaceholder: "Reminder text",
    extraPlaceholder: "Time HH:MM (or mins from now)",
    defaultValue: "",
  },
  add_note: {
    label: "Save quick note",
    valuePlaceholder: "Note text",
    defaultValue: "",
  },
  set_theme: {
    label: "Switch theme",
    valuePlaceholder: "light or dark",
    defaultValue: "dark",
  },
  set_low_data: {
    label: "Low-data mode",
    valuePlaceholder: "on or off",
    defaultValue: "on",
  },
  navigate_tab: {
    label: "Open Ankita tab",
    valuePlaceholder: "chat, revision, timetable, or tools",
    defaultValue: "revision",
  },
  open_app: {
    label: "Open app or portal",
    valuePlaceholder: "WhatsApp, NCERT, Maps, Drive...",
    defaultValue: "WhatsApp",
  },
  call_contact: {
    label: "Call contact (one-tap link)",
    valuePlaceholder: "mom, dad, or phone number",
    defaultValue: "mom",
  },
  sms_contact: {
    label: "SMS / WhatsApp contact",
    valuePlaceholder: "mom, dad, or phone number",
    extraPlaceholder: "Message text",
    defaultValue: "mom",
  },
  webhook: {
    label: "MacroDroid / IFTTT Webhook (https)",
    valuePlaceholder: "https://trigger.macrodroid.com/...",
    extraPlaceholder: "Optional label (e.g., Turn on DND)",
    defaultValue: "",
  },
};

function makeStepId(): string {
  return `st-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`;
}

function summarizeStep(step: AutomationStep): string {
  switch (step.kind) {
    case "start_timer":
      return `${step.value} min focus timer`;
    case "set_alarm":
      return `Alarm ${step.value}${step.extra ? ` (${step.extra})` : ""}`;
    case "add_reminder":
      return `Reminder "${step.value}"${step.extra ? ` at ${step.extra}` : ""}`;
    case "add_note":
      return `Note "${step.value.slice(0, 32)}${step.value.length > 32 ? "..." : ""}"`;
    case "set_theme":
      return `${step.value === "dark" ? "Dark" : "Light"} theme`;
    case "set_low_data":
      return `Low-data ${step.value === "off" ? "off" : "on"}`;
    case "navigate_tab":
      return `Open ${step.value}`;
    case "open_app":
      return `Open ${step.value}`;
    case "call_contact":
      return `Call ${step.value}`;
    case "sms_contact":
      return `SMS/WA ${step.value}`;
    case "webhook":
      return step.extra?.trim() || "Trigger phone webhook";
    default:
      return step.value;
  }
}

function isAllowedAppUrl(raw: string): { ok: boolean; external: boolean; url: string } {
  const trimmed = raw.trim();
  const lower = trimmed.toLowerCase();
  if (lower.startsWith("https://")) {
    try {
      new URL(trimmed);
      return { ok: true, external: true, url: trimmed };
    } catch {
      return { ok: false, external: true, url: trimmed };
    }
  }
  if (lower.startsWith("tel:") || lower.startsWith("sms:") || lower.startsWith("mailto:")) {
    return { ok: true, external: false, url: trimmed };
  }
  return { ok: false, external: true, url: trimmed };
}

function isHttpsUrl(raw: string): boolean {
  const trimmed = raw.trim();
  if (!trimmed.toLowerCase().startsWith("https://")) return false;
  try {
    const parsed = new URL(trimmed);
    return parsed.protocol === "https:";
  } catch {
    return false;
  }
}

export function AutomationsView({
  apps,
  automations,
  contacts,
  autoOpenApps,
  onToggleAutoOpenApps,
  onRunAutomation,
  onTogglePauseAutomation,
  onAddAutomation,
  onDeleteAutomation,
  onAddApp,
  onDeleteApp,
  onNotify,
}: AutomationsViewProps) {
  const [appCategory, setAppCategory] =
    useState<"All" | AppConnector["category"]>("All");

  // New Routine builder state
  const [showRoutineForm, setShowRoutineForm] = useState(false);
  const [routineName, setRoutineName] = useState("");
  const [routineTrigger, setRoutineTrigger] = useState("");
  const [routineDesc, setRoutineDesc] = useState("");
  const [condField, setCondField] = useState<AutomationCondition["field"]>("always");
  const [condValue, setCondValue] = useState("");
  const [scheduleTime, setScheduleTime] = useState("");
  const [recurring, setRecurring] = useState<"none" | "daily" | "weekdays">("none");
  const [draftSteps, setDraftSteps] = useState<AutomationStep[]>([
    { id: makeStepId(), kind: "start_timer", value: "25" },
  ]);
  const [routineError, setRoutineError] = useState<string | null>(null);

  // Add App connector state
  const [showAppForm, setShowAppForm] = useState(false);
  const [appName, setAppName] = useState("");
  const [appUrl, setAppUrl] = useState("https://");
  const [appCat, setAppCat] = useState<AppConnector["category"]>("Custom");
  const [appDesc, setAppDesc] = useState("");
  const [appError, setAppError] = useState<string | null>(null);

  // Webhook quick test state
  const [testWebhookUrl, setTestWebhookUrl] = useState("");
  const [testingWebhook, setTestingWebhook] = useState(false);

  const filteredApps = useMemo(() => {
    if (appCategory === "All") return apps;
    return apps.filter((a) => a.category === appCategory);
  }, [apps, appCategory]);

  const handleAddDraftStep = () => {
    setDraftSteps((prev) => [
      ...prev,
      { id: makeStepId(), kind: "open_app", value: "WhatsApp" },
    ]);
  };

  const handleUpdateDraftStep = (
    id: string,
    patch: Partial<AutomationStep>
  ) => {
    setDraftSteps((prev) =>
      prev.map((s) => {
        if (s.id !== id) return s;
        if (patch.kind && patch.kind !== s.kind) {
          return {
            id: s.id,
            kind: patch.kind,
            value: STEP_KIND_META[patch.kind].defaultValue,
            extra: "",
          };
        }
        return { ...s, ...patch };
      })
    );
  };

  const handleRemoveDraftStep = (id: string) => {
    setDraftSteps((prev) => prev.filter((s) => s.id !== id));
  };

  const handleCreateRoutine = (e: React.FormEvent) => {
    e.preventDefault();
    setRoutineError(null);
    const name = routineName.trim();
    const trigger = (routineTrigger.trim() || name).toLowerCase();
    if (!name) {
      setRoutineError("Give your routine a short name.");
      return;
    }
    const cleanSteps = draftSteps
      .map((s) => ({
        ...s,
        value: s.value.trim(),
        extra: s.extra?.trim() || undefined,
      }))
      .filter((s) => s.value.length > 0);

    if (cleanSteps.length === 0) {
      setRoutineError("Add at least one step with a value.");
      return;
    }

    for (const step of cleanSteps) {
      if (step.kind === "webhook" && !isHttpsUrl(step.value)) {
        setRoutineError("Webhook URLs must start with https:// for safety.");
        return;
      }
      if (step.kind === "set_alarm" && !/^\d{1,2}:\d{2}$/.test(step.value)) {
        setRoutineError("Alarm time must use HH:MM format (e.g., 06:00 or 18:30).");
        return;
      }
    }

    const description =
      routineDesc.trim() || cleanSteps.map(summarizeStep).join(" + ");

    onAddAutomation({
      id: `auto-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
      name,
      description,
      trigger,
      steps: cleanSteps,
      condition:
        condField === "always"
          ? undefined
          : { field: condField, value: condValue.trim() || undefined },
      scheduleTime: scheduleTime.trim() || undefined,
      recurring,
      paused: false,
      lastStatus: "idle",
    });

    setRoutineName("");
    setRoutineTrigger("");
    setRoutineDesc("");
    setCondField("always");
    setCondValue("");
    setScheduleTime("");
    setRecurring("none");
    setDraftSteps([{ id: makeStepId(), kind: "start_timer", value: "25" }]);
    setShowRoutineForm(false);
  };

  const handleCreateApp = (e: React.FormEvent) => {
    e.preventDefault();
    setAppError(null);
    const name = appName.trim();
    if (!name) {
      setAppError("Enter an app name.");
      return;
    }
    const check = isAllowedAppUrl(appUrl);
    if (!check.ok) {
      setAppError("URL must start with https://, tel:, sms:, or mailto:.");
      return;
    }

    const lowerName = name.toLowerCase();
    const keywords = Array.from(
      new Set([
        lowerName,
        ...lowerName.split(/\s+/).filter((w) => w.length >= 2),
      ])
    );

    onAddApp({
      id: `app-custom-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
      name,
      category: appCat,
      url: check.url,
      description: appDesc.trim() || "Custom connected app shortcut.",
      external: check.external,
      keywords,
      isCustom: true,
    });

    setAppName("");
    setAppUrl("https://");
    setAppCat("Custom");
    setAppDesc("");
    setShowAppForm(false);
  };

  const handleTestWebhook = async (e: React.FormEvent) => {
    e.preventDefault();
    const url = testWebhookUrl.trim();
    if (!isHttpsUrl(url)) {
      onNotify("Webhook URL must start with https://");
      return;
    }
    setTestingWebhook(true);
    try {
      await fetch(url, { mode: "no-cors" });
      onNotify("Test webhook sent from your browser to your phone.");
    } catch {
      onNotify("Could not send webhook request. Check the URL and internet.");
    } finally {
      setTestingWebhook(false);
    }
  };

  return (
    <div className="space-y-8">
      {/* Auto-Open Preference */}
      <section className="flex flex-col gap-3 rounded-2xl border border-[#DDE2E8] bg-white p-4 sm:flex-row sm:items-center sm:justify-between dark:border-[#283140] dark:bg-[#151B23]">
        <div className="min-w-0">
          <p className="text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
            Auto-open apps on command
          </p>
          <p className="mt-0.5 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
            Tries to launch the matching app, dialer, or SMS immediately when you send a command or tap Run. For best results on mobile, open Ankita in its own browser tab (preview frames and popup blockers may still require one tap on the backup card).
          </p>
        </div>
        <button
          type="button"
          role="switch"
          aria-checked={autoOpenApps}
          onClick={() => onToggleAutoOpenApps(!autoOpenApps)}
          className={`min-h-[40px] shrink-0 whitespace-nowrap rounded-xl px-4 text-xs font-semibold transition-colors ${
            autoOpenApps
              ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
              : "border border-[#DDE2E8] bg-[#F6F7F9] text-[#525C6E] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4]"
          }`}
        >
          {autoOpenApps ? "On" : "Off"}
        </button>
      </section>

      {/* Multi-Step Automation Routines */}
      <section className="space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
              Automation Routines (<span className="tabular-nums">{automations.length}</span>)
            </h2>
            <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
              Chain multiple actions into one command. Type{" "}
              <code className="font-mono text-[#0F5C6E] dark:text-[#38A3B8]">
                run morning study
              </code>{" "}
              or say it in Talk Live.
            </p>
          </div>
          <button
            type="button"
            onClick={() => setShowRoutineForm((v) => !v)}
            className="inline-flex min-h-[38px] shrink-0 items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5] dark:hover:bg-[#1D2530]"
          >
            {showRoutineForm ? (
              <>
                <X className="h-4 w-4" />
                <span>Close</span>
              </>
            ) : (
              <>
                <Plus className="h-4 w-4" />
                <span>New Routine</span>
              </>
            )}
          </button>
        </div>

        {showRoutineForm && (
          <form
            onSubmit={handleCreateRoutine}
            className="space-y-4 rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#151B23]"
          >
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
              <input
                type="text"
                required
                value={routineName}
                onChange={(e) => setRoutineName(e.target.value)}
                placeholder="Routine name (e.g., Coaching Time)"
                className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
              <input
                type="text"
                value={routineTrigger}
                onChange={(e) => setRoutineTrigger(e.target.value)}
                placeholder="Voice/chat trigger (e.g., coaching time)"
                className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
            </div>

            <input
              type="text"
              value={routineDesc}
              onChange={(e) => setRoutineDesc(e.target.value)}
              placeholder="Short description (optional — auto-generated from steps)"
              className="min-h-[44px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
            />

            <div className="space-y-2">
              <div className="flex items-center justify-between">
                <p className="text-xs font-medium text-[#525C6E] dark:text-[#93A0B4]">
                  Steps ({draftSteps.length})
                </p>
                <button
                  type="button"
                  onClick={handleAddDraftStep}
                  className="inline-flex min-h-[34px] items-center gap-1 rounded-lg bg-[#E6F2F4] px-2.5 text-xs font-medium text-[#0F5C6E] dark:bg-[#132C34] dark:text-[#38A3B8]"
                >
                  <Plus className="h-3.5 w-3.5" />
                  <span>Add Step</span>
                </button>
              </div>

              {draftSteps.map((step, index) => {
                const meta = STEP_KIND_META[step.kind];
                return (
                  <div
                    key={step.id}
                    className="grid grid-cols-1 gap-2 rounded-xl border border-[#EDF0F4] bg-[#F6F7F9] p-3 sm:grid-cols-12 dark:border-[#232C3A] dark:bg-[#0D1117]"
                  >
                    <select
                      aria-label={`Step ${index + 1} action type`}
                      value={step.kind}
                      onChange={(e) =>
                        handleUpdateDraftStep(step.id, {
                          kind: e.target.value as AutomationStepKind,
                        })
                      }
                      className="min-h-[42px] rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs font-medium text-[#141923] sm:col-span-4 dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                    >
                      {(Object.keys(STEP_KIND_META) as AutomationStepKind[]).map(
                        (k) => (
                          <option key={k} value={k}>
                            {STEP_KIND_META[k].label}
                          </option>
                        )
                      )}
                    </select>

                    {step.kind === "set_theme" ? (
                      <select
                        value={step.value}
                        onChange={(e) =>
                          handleUpdateDraftStep(step.id, { value: e.target.value })
                        }
                        className="min-h-[42px] rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs text-[#141923] sm:col-span-7 dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                      >
                        <option value="light">Light mode</option>
                        <option value="dark">Dark mode</option>
                      </select>
                    ) : step.kind === "set_low_data" ? (
                      <select
                        value={step.value}
                        onChange={(e) =>
                          handleUpdateDraftStep(step.id, { value: e.target.value })
                        }
                        className="min-h-[42px] rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs text-[#141923] sm:col-span-7 dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                      >
                        <option value="on">Turn ON</option>
                        <option value="off">Turn OFF</option>
                      </select>
                    ) : step.kind === "navigate_tab" ? (
                      <select
                        value={step.value}
                        onChange={(e) =>
                          handleUpdateDraftStep(step.id, { value: e.target.value })
                        }
                        className="min-h-[42px] rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs text-[#141923] sm:col-span-7 dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                      >
                        <option value="chat">Chat</option>
                        <option value="revision">Revision</option>
                        <option value="timetable">Timetable</option>
                        <option value="tools">Tools</option>
                      </select>
                    ) : (
                      <>
                        <input
                          type={step.kind === "webhook" ? "url" : "text"}
                          value={step.value}
                          onChange={(e) =>
                            handleUpdateDraftStep(step.id, {
                              value: e.target.value,
                            })
                          }
                          placeholder={meta.valuePlaceholder}
                          className={`min-h-[42px] rounded-lg border border-[#DDE2E8] bg-white px-3 text-xs text-[#141923] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5] ${
                            meta.extraPlaceholder ? "sm:col-span-3" : "sm:col-span-7"
                          }`}
                        />
                        {meta.extraPlaceholder && (
                          <input
                            type="text"
                            value={step.extra || ""}
                            onChange={(e) =>
                              handleUpdateDraftStep(step.id, {
                                extra: e.target.value,
                              })
                            }
                            placeholder={meta.extraPlaceholder}
                            className="min-h-[42px] rounded-lg border border-[#DDE2E8] bg-white px-3 text-xs text-[#141923] sm:col-span-4 dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                          />
                        )}
                      </>
                    )}

                    <div className="flex justify-end sm:col-span-1">
                      <button
                        type="button"
                        disabled={draftSteps.length <= 1}
                        onClick={() => handleRemoveDraftStep(step.id)}
                        aria-label="Remove step"
                        className="flex h-[42px] w-[42px] items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] hover:text-red-600 disabled:opacity-30 dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
                      >
                        <Trash2 className="h-4 w-4" />
                      </button>
                    </div>
                  </div>
                );
              })}

              {contacts.length > 0 && (
                <p className="text-[11px] text-[#525C6E] dark:text-[#93A0B4]">
                  Saved contact names you can use in Call/SMS steps:{" "}
                  {contacts.map((c) => c.name).join(", ")}
                </p>
              )}
            </div>

            <div className="grid grid-cols-1 gap-2 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 sm:grid-cols-4 dark:border-[#1E2940] dark:bg-[#05070D]">
              <select
                value={condField}
                onChange={(e) => setCondField(e.target.value as AutomationCondition["field"])}
                className="min-h-[36px] rounded-lg border border-[#DDE2E8] bg-white px-2 text-xs text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
              >
                <option value="always">IF: Always run</option>
                <option value="online">IF: Online only</option>
                <option value="low_data_on">IF: Low-data ON</option>
                <option value="time_after">IF: Time after (HH:MM)</option>
                <option value="time_before">IF: Time before (HH:MM)</option>
                <option value="battery_below">IF: Battery below %</option>
              </select>
              <input
                type="text"
                value={condValue}
                disabled={condField === "always" || condField === "online" || condField === "low_data_on"}
                onChange={(e) => setCondValue(e.target.value)}
                placeholder={condField === "battery_below" ? "e.g. 30" : "HH:MM e.g. 20:00"}
                className="min-h-[36px] rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs text-[#141923] disabled:opacity-40 dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
              />
              <input
                type="time"
                value={scheduleTime}
                onChange={(e) => setScheduleTime(e.target.value)}
                aria-label="Scheduled trigger time"
                className="min-h-[36px] rounded-lg border border-[#DDE2E8] bg-white px-2 text-xs text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
              />
              <select
                value={recurring}
                onChange={(e) => setRecurring(e.target.value as "none" | "daily" | "weekdays")}
                className="min-h-[36px] rounded-lg border border-[#DDE2E8] bg-white px-2 text-xs text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
              >
                <option value="none">Manual / One-time</option>
                <option value="daily">Recurring: Daily</option>
                <option value="weekdays">Recurring: Weekdays</option>
              </select>
            </div>

            {routineError && (
              <p className="text-xs font-medium text-red-600 dark:text-red-400">
                {routineError}
              </p>
            )}

            <div className="flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setShowRoutineForm(false)}
                className="min-h-[40px] rounded-xl px-4 text-xs font-medium text-[#525C6E] dark:text-[#93A0B4]"
              >
                Cancel
              </button>
              <button
                type="submit"
                className="min-h-[40px] rounded-xl bg-[#0F5C6E] px-5 text-xs font-medium text-white hover:bg-[#0B4654] dark:bg-[#22D3EE] dark:text-[#05070D]"
              >
                Save Routine
              </button>
            </div>
          </form>
        )}

        <div className="divide-y divide-[#DDE2E8] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white dark:divide-[#1E2940] dark:border-[#1E2940] dark:bg-[#0B101B]">
          {automations.map((routine) => (
            <div
              key={routine.id}
              className="flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between"
            >
              <div className="min-w-0">
                <div className="flex flex-wrap items-baseline gap-x-2 gap-y-0.5">
                  <h3 className={`text-sm font-semibold ${routine.paused ? "text-[#94A3B8] line-through" : "text-[#141923] dark:text-[#EDF2FA]"}`}>
                    {routine.name}
                  </h3>
                  <span className="font-mono text-[11px] text-[#0F5C6E] dark:text-[#22D3EE]">
                    run {routine.trigger}
                  </span>
                  {routine.condition && routine.condition.field !== "always" && (
                    <span className="font-mono text-[11px] text-[#7C3AED] dark:text-[#C084FC]">
                      IF {routine.condition.field}
                      {routine.condition.value ? ` ${routine.condition.value}` : ""}
                    </span>
                  )}
                  {routine.scheduleTime && (
                    <span className="font-mono text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                      @{routine.scheduleTime} ({routine.recurring || "once"})
                    </span>
                  )}
                </div>
                <p className="mt-1 text-xs leading-relaxed text-[#525C6E] dark:text-[#94A3B8]">
                  <span className="tabular-nums">{routine.steps.length}</span>{" "}
                  step{routine.steps.length === 1 ? "" : "s"}
                  <span aria-hidden="true"> · </span>
                  {routine.steps.map(summarizeStep).join(" · ")}
                </p>
                {routine.lastStatus && routine.lastStatus !== "idle" && (
                  <p className="mt-1 text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                    Status: <span className="font-medium capitalize text-[#0F5C6E] dark:text-[#22D3EE]">{routine.lastStatus}</span>
                    {routine.lastSummary ? ` · ${routine.lastSummary}` : ""}
                  </p>
                )}
              </div>
              <div className="flex shrink-0 items-center gap-1.5">
                {onTogglePauseAutomation && (
                  <button
                    type="button"
                    onClick={() => onTogglePauseAutomation(routine.id)}
                    title={routine.paused ? "Resume routine" : "Pause routine"}
                    className="flex h-[38px] w-[38px] items-center justify-center rounded-xl border border-[#DDE2E8] text-[#525C6E] hover:text-[#141923] dark:border-[#1E2940] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                  >
                    {routine.paused ? <Play className="h-3.5 w-3.5" /> : <Pause className="h-3.5 w-3.5" />}
                  </button>
                )}
                <button
                  type="button"
                  disabled={routine.paused}
                  onClick={() => onRunAutomation(routine)}
                  className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-3.5 text-xs font-medium text-white hover:bg-[#0B4654] disabled:opacity-45 dark:bg-[#22D3EE] dark:text-[#05070D]"
                >
                  {routine.lastStatus === "error" || routine.lastStatus === "cancelled" ? (
                    <RotateCcw className="h-3.5 w-3.5" />
                  ) : (
                    <Play className="h-3.5 w-3.5" />
                  )}
                  <span>{routine.lastStatus === "error" ? "Retry" : "Run"}</span>
                </button>
                <button
                  type="button"
                  onClick={() => onDeleteAutomation(routine.id)}
                  aria-label={`Delete ${routine.name}`}
                  className="flex h-[38px] w-[38px] items-center justify-center rounded-xl text-[#525C6E] hover:bg-[#EDF0F4] hover:text-red-600 dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
                >
                  <Trash2 className="h-4 w-4" />
                </button>
              </div>
            </div>
          ))}
        </div>
      </section>

      {/* Connected Phone Apps */}
      <section className="space-y-3 border-t border-[#DDE2E8] pt-6 dark:border-[#283140]">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
              Connected Phone Apps (<span className="tabular-nums">{apps.length}</span>)
            </h2>
            <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
              One-tap deep links from here, Chat (e.g., &ldquo;open whatsapp&rdquo;, &ldquo;open maps gaya junction&rdquo;), or Talk Live.
            </p>
          </div>
          <button
            type="button"
            onClick={() => setShowAppForm((v) => !v)}
            className="inline-flex min-h-[38px] shrink-0 items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5] dark:hover:bg-[#1D2530]"
          >
            {showAppForm ? (
              <>
                <X className="h-4 w-4" />
                <span>Close</span>
              </>
            ) : (
              <>
                <Plus className="h-4 w-4" />
                <span>Add App</span>
              </>
            )}
          </button>
        </div>

        {showAppForm && (
          <form
            onSubmit={handleCreateApp}
            className="space-y-3 rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#151B23]"
          >
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
              <input
                type="text"
                required
                value={appName}
                onChange={(e) => setAppName(e.target.value)}
                placeholder="App name (e.g., Spotify)"
                className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
              <input
                type="text"
                required
                value={appUrl}
                onChange={(e) => setAppUrl(e.target.value)}
                placeholder="https://... or tel: / sms: / mailto:"
                className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 font-mono text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
              <select
                value={appCat}
                onChange={(e) =>
                  setAppCat(e.target.value as AppConnector["category"])
                }
                aria-label="App category"
                className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs font-medium text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              >
                <option value="Custom">Custom</option>
                <option value="Communication">Communication</option>
                <option value="Google Apps">Google Apps</option>
                <option value="Study & Media">Study &amp; Media</option>
              </select>
            </div>
            <input
              type="text"
              value={appDesc}
              onChange={(e) => setAppDesc(e.target.value)}
              placeholder="Short note (optional)"
              className="min-h-[44px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
            />
            {appError && (
              <p className="text-xs font-medium text-red-600 dark:text-red-400">
                {appError}
              </p>
            )}
            <div className="flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setShowAppForm(false)}
                className="min-h-[38px] rounded-xl px-4 text-xs font-medium text-[#525C6E] dark:text-[#93A0B4]"
              >
                Cancel
              </button>
              <button
                type="submit"
                className="min-h-[38px] rounded-xl bg-[#0F5C6E] px-5 text-xs font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
              >
                Save App
              </button>
            </div>
          </form>
        )}

        <div className="flex items-center gap-1.5 overflow-x-auto pb-1 subtle-scroll">
          {APP_CATEGORIES.map((cat) => (
            <button
              key={cat}
              type="button"
              onClick={() => setAppCategory(cat)}
              className={`min-h-[38px] shrink-0 whitespace-nowrap rounded-lg px-3 py-1.5 text-xs font-medium transition-colors ${
                appCategory === cat
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "border border-[#DDE2E8] bg-white text-[#525C6E] hover:text-[#141923] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#93A0B4]"
              }`}
            >
              {cat}
            </button>
          ))}
        </div>

        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {filteredApps.map((app) => (
            <div
              key={app.id}
              className="flex flex-col justify-between rounded-2xl border border-[#DDE2E8] bg-white p-4 transition-colors hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#151B23] dark:hover:border-[#38A3B8]"
            >
              <div>
                <div className="flex items-start justify-between gap-2">
                  <a
                    href={app.url}
                    target={app.external ? "_blank" : undefined}
                    rel={app.external ? "noopener noreferrer" : undefined}
                    className="group flex flex-1 items-center gap-1.5 text-sm font-semibold text-[#141923] hover:text-[#0F5C6E] dark:text-[#E8EEF5] dark:hover:text-[#38A3B8]"
                  >
                    <span className="truncate">{app.name}</span>
                    {app.external && (
                      <ExternalLink className="h-3.5 w-3.5 shrink-0 text-[#525C6E] group-hover:text-[#0F5C6E] dark:text-[#93A0B4]" />
                    )}
                  </a>
                  {app.isCustom && (
                    <button
                      type="button"
                      onClick={() => onDeleteApp(app.id)}
                      aria-label={`Remove ${app.name}`}
                      className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] hover:text-red-600 dark:text-[#93A0B4]"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  )}
                </div>
                <p className="mt-1 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                  {app.description}
                </p>
              </div>
              <div className="mt-3 flex items-center justify-between gap-2">
                <span className="text-[11px] text-[#525C6E] dark:text-[#93A0B4]">
                  {app.category}
                  {!app.external ? " · Native app" : ""}
                </span>
                <a
                  href={app.url}
                  target={app.external ? "_blank" : undefined}
                  rel={app.external ? "noopener noreferrer" : undefined}
                  className="text-xs font-medium text-[#0F5C6E] hover:underline dark:text-[#38A3B8]"
                >
                  Open
                </a>
              </div>
            </div>
          ))}
        </div>
      </section>

      {/* Free Android / iPhone Hardware Automation Bridge */}
      <section className="space-y-3 border-t border-[#DDE2E8] pt-6 dark:border-[#283140]">
        <div>
          <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
            Android &amp; Phone Hardware Bridge (Free)
          </h2>
          <p className="mt-1 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
            A web browser cannot flip Wi-Fi, Bluetooth, Brightness, Flashlight, or Do Not Disturb by itself. On Android, you can bridge Ankita to real phone controls for free using a Webhook trigger in MacroDroid (free tier) or IFTTT:
          </p>
        </div>

        <ol className="list-decimal space-y-1.5 pl-5 text-xs leading-relaxed text-[#141923] dark:text-[#E8EEF5]">
          <li>
            Install the free <strong>MacroDroid</strong> app on Android (or use{" "}
            <strong>IFTTT</strong> / iPhone <strong>Shortcuts</strong>).
          </li>
          <li>
            Create a Macro with Trigger <strong>Webhook (URL)</strong>, choose any phone Action (e.g., Turn on Do Not Disturb, set Brightness 40%, Toggle Wi-Fi, Launch an app), and copy its <code className="font-mono">https://</code> URL.
          </li>
          <li>
            Paste that URL as a <strong>MacroDroid / IFTTT Webhook</strong> step in any Ankita routine above. Ankita calls it directly from your phone&apos;s browser (never routed through our server).
          </li>
        </ol>

        <form
          onSubmit={(e) => void handleTestWebhook(e)}
          className="flex flex-col gap-2 rounded-2xl border border-[#DDE2E8] bg-white p-4 sm:flex-row sm:items-center dark:border-[#283140] dark:bg-[#151B23]"
        >
          <input
            type="url"
            value={testWebhookUrl}
            onChange={(e) => setTestWebhookUrl(e.target.value)}
            placeholder="https://trigger.macrodroid.com/your-id/study_mode"
            className="min-h-[44px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 font-mono text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
          />
          <button
            type="submit"
            disabled={testingWebhook || !testWebhookUrl.trim()}
            className="inline-flex min-h-[44px] shrink-0 items-center justify-center gap-1.5 whitespace-nowrap rounded-xl bg-[#0F5C6E] px-4 text-xs font-medium text-white hover:bg-[#0B4654] disabled:opacity-50 dark:bg-[#38A3B8] dark:text-[#0B1117]"
          >
            <Send className="h-3.5 w-3.5" />
            <span>{testingWebhook ? "Sending..." : "Test Webhook"}</span>
          </button>
        </form>
      </section>
    </div>
  );
}
