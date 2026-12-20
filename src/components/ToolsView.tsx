import React, { useMemo, useState } from "react";
import {
  Bell,
  CalendarPlus,
  Check,
  Download,
  ExternalLink,
  MessageSquare,
  Phone,
  Play,
  Plus,
  Trash2,
  Volume2,
} from "lucide-react";
import {
  buildCallActionLinks,
  buildMessageActionLinks,
  computeNextAlarmTimestamp,
  downloadIcsEvent,
  formatTime12h,
  playChime,
} from "../lib/phoneActions";
import { COMMAND_HELP_ITEMS, FREE_RESOURCES } from "../lib/resources";
import type {
  ActionLogEntry,
  AlarmItem,
  AppConnector,
  AutomationRoutine,
  FreeResource,
  QuickContact,
  QuickNote,
  ReminderItem,
} from "../types";
import { ApiManagerView } from "./ApiManagerView";
import { AutomationsView } from "./AutomationsView";
import { FreeKitView } from "./FreeKitView";

interface ToolsViewProps {
  notes: QuickNote[];
  contacts: QuickContact[];
  alarms: AlarmItem[];
  reminders: ReminderItem[];
  apps: AppConnector[];
  automations: AutomationRoutine[];
  autoOpenApps: boolean;
  onToggleAutoOpenApps: (enabled: boolean) => void;
  onAddNote: (text: string) => void;
  onDeleteNote: (id: string) => void;
  onAddContact: (name: string, alias: string, phone: string) => void;
  onDeleteContact: (id: string) => void;
  onAddAlarm: (time: string, label: string, repeatDaily: boolean) => void;
  onToggleAlarm: (id: string) => void;
  onDeleteAlarm: (id: string) => void;
  onAddReminder: (title: string, dueAt: number) => void;
  onToggleReminder: (id: string) => void;
  onDeleteReminder: (id: string) => void;
  onRunAutomation: (routine: AutomationRoutine) => void;
  onAddAutomation: (routine: AutomationRoutine) => void;
  onDeleteAutomation: (id: string) => void;
  onTogglePauseAutomation?: (id: string) => void;
  onAddApp: (app: AppConnector) => void;
  onDeleteApp: (id: string) => void;
  actionLog: ActionLogEntry[];
  memorySummary: {
    sessionState: string;
    longTermRecall: string;
    operationalMemory: string;
  };
  onClearActionLog: () => void;
  onRunCommand: (command: string) => void;
  onExportAll: () => void;
  onNotify: (msg: string) => void;
  defaultCity?: string;
}

const CATEGORIES: Array<"All" | FreeResource["category"]> = [
  "All",
  "Books & Lectures",
  "Bihar & India Exams",
  "Scholarships",
  "Free Tools",
];

function defaultReminderDatetime(): string {
  const d = new Date(Date.now() + 60 * 60 * 1000);
  d.setMinutes(Math.ceil(d.getMinutes() / 5) * 5, 0, 0);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(
    d.getHours()
  )}:${pad(d.getMinutes())}`;
}

export function ToolsView({
  notes,
  contacts,
  alarms,
  reminders,
  apps,
  automations,
  autoOpenApps,
  onToggleAutoOpenApps,
  onAddNote,
  onDeleteNote,
  onAddContact,
  onDeleteContact,
  onAddAlarm,
  onToggleAlarm,
  onDeleteAlarm,
  onAddReminder,
  onToggleReminder,
  onDeleteReminder,
  onRunAutomation,
  onAddAutomation,
  onDeleteAutomation,
  onTogglePauseAutomation,
  onAddApp,
  onDeleteApp,
  actionLog,
  memorySummary,
  onClearActionLog,
  onRunCommand,
  onExportAll,
  onNotify,
  defaultCity,
}: ToolsViewProps) {
  const [section, setSection] = useState<
    "phone" | "automations" | "apis" | "freekit" | "resources" | "commands"
  >("phone");
  const [confirmClearLog, setConfirmClearLog] = useState(false);
  const [category, setCategory] =
    useState<"All" | FreeResource["category"]>("All");
  const [noteInput, setNoteInput] = useState("");

  // Contact form
  const [contactName, setContactName] = useState("");
  const [contactAlias, setContactAlias] = useState("");
  const [contactPhone, setContactPhone] = useState("");
  const [showContactForm, setShowContactForm] = useState(contacts.length === 0);

  // Alarm form
  const [alarmTime, setAlarmTime] = useState("06:00");
  const [alarmLabel, setAlarmLabel] = useState("Morning Study");
  const [alarmDaily, setAlarmDaily] = useState(true);

  // Reminder form
  const [reminderTitle, setReminderTitle] = useState("");
  const [reminderWhen, setReminderWhen] = useState(defaultReminderDatetime);

  const [notifPerm, setNotifPerm] = useState<string>(() =>
    typeof Notification !== "undefined" ? Notification.permission : "unsupported"
  );

  const filteredResources = useMemo(() => {
    if (category === "All") return FREE_RESOURCES;
    return FREE_RESOURCES.filter((r) => r.category === category);
  }, [category]);

  const handleNoteSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!noteInput.trim()) return;
    onAddNote(noteInput.trim());
    setNoteInput("");
  };

  const handleContactSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!contactName.trim() || !contactPhone.trim()) return;
    onAddContact(contactName.trim(), contactAlias.trim(), contactPhone.trim());
    setContactName("");
    setContactAlias("");
    setContactPhone("");
    setShowContactForm(false);
  };

  const handleAlarmSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!alarmTime) return;
    onAddAlarm(alarmTime, alarmLabel.trim() || "Study Alarm", alarmDaily);
    setAlarmLabel("Study Alarm");
  };

  const handleReminderSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!reminderTitle.trim() || !reminderWhen) return;
    const dueAt = new Date(reminderWhen).getTime();
    if (!Number.isFinite(dueAt)) return;
    onAddReminder(reminderTitle.trim(), dueAt);
    setReminderTitle("");
    setReminderWhen(defaultReminderDatetime());
  };

  const requestNotifications = async () => {
    if (typeof Notification === "undefined") {
      onNotify("Browser notifications are not supported here.");
      return;
    }
    try {
      const perm = await Notification.requestPermission();
      setNotifPerm(perm);
      onNotify(
        perm === "granted"
          ? "Alerts enabled for reminders and alarms."
          : "Notification permission was not granted."
      );
    } catch {
      onNotify("Could not enable notifications.");
    }
  };

  return (
    <div className="h-full overflow-y-auto bg-[#F6F7F9] px-4 py-6 subtle-scroll dark:bg-[#0D1117] sm:px-6">
      <div className="mx-auto max-w-4xl space-y-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
          <div>
            <h1 className="font-display text-2xl font-semibold tracking-tight text-[#141923] dark:text-[#EDF2FA]">
              Phone, Apps &amp; Automations
            </h1>
            <p className="mt-1 text-sm text-[#525C6E] dark:text-[#94A3B8]">
              One-tap calls, SMS, alarms, reminders, IF/ELSE workflows, utilities, and quick notes.
            </p>
          </div>

          <div className="inline-flex overflow-x-auto rounded-xl border border-[#DDE2E8] bg-white p-1 dark:border-[#283140] dark:bg-[#151B23]">
            <button
              type="button"
              onClick={() => setSection("phone")}
              className={`min-h-[38px] shrink-0 whitespace-nowrap rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors ${
                section === "phone"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              Phone & Alarms
            </button>
            <button
              type="button"
              onClick={() => setSection("automations")}
              className={`min-h-[38px] shrink-0 whitespace-nowrap rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors ${
                section === "automations"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              Automations
            </button>
            <button
              type="button"
              onClick={() => setSection("apis")}
              className={`min-h-[38px] shrink-0 whitespace-nowrap rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors ${
                section === "apis"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              AI APIs
            </button>
            <button
              type="button"
              onClick={() => setSection("freekit")}
              className={`min-h-[38px] shrink-0 whitespace-nowrap rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors ${
                section === "freekit"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              Utilities
            </button>
            <button
              type="button"
              onClick={() => setSection("resources")}
              className={`min-h-[38px] shrink-0 whitespace-nowrap rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors ${
                section === "resources"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              Web Portals
            </button>
            <button
              type="button"
              onClick={() => setSection("commands")}
              className={`min-h-[38px] shrink-0 whitespace-nowrap rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors ${
                section === "commands"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              Commands & Notes
            </button>
          </div>
        </div>

        {section === "apis" && <ApiManagerView onNotify={onNotify} />}

        {section === "freekit" && (
          <FreeKitView
            defaultCity={defaultCity || "Gaya"}
            onSaveNote={(text) => onAddNote(text)}
            onNotify={onNotify}
          />
        )}

        {section === "automations" && (
          <AutomationsView
            apps={apps}
            automations={automations}
            contacts={contacts}
            autoOpenApps={autoOpenApps}
            onToggleAutoOpenApps={onToggleAutoOpenApps}
            onRunAutomation={onRunAutomation}
            onAddAutomation={onAddAutomation}
            onDeleteAutomation={onDeleteAutomation}
            onTogglePauseAutomation={onTogglePauseAutomation}
            onAddApp={onAddApp}
            onDeleteApp={onDeleteApp}
            onNotify={onNotify}
          />
        )}

        {section === "phone" && (
          <div className="space-y-8">
            {/* Quick Contacts for One-Command Call & SMS */}
            <section className="space-y-3">
              <div className="flex items-center justify-between gap-2">
                <div>
                  <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
                    Quick Contacts
                  </h2>
                  <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
                    Phone numbers stay strictly on your device. Then say &ldquo;call mom&rdquo; or &ldquo;send sms to dad&rdquo; in Chat or Talk Live.
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => setShowContactForm((v) => !v)}
                  className="inline-flex min-h-[38px] shrink-0 items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                >
                  <Plus className="h-4 w-4" />
                  <span>Add</span>
                </button>
              </div>

              {showContactForm && (
                <form
                  onSubmit={handleContactSubmit}
                  className="grid grid-cols-1 gap-2.5 rounded-2xl border border-[#DDE2E8] bg-white p-4 sm:grid-cols-3 dark:border-[#283140] dark:bg-[#151B23]"
                >
                  <input
                    type="text"
                    required
                    value={contactName}
                    onChange={(e) => setContactName(e.target.value)}
                    placeholder="Name (e.g., Mom)"
                    className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                  />
                  <input
                    type="tel"
                    required
                    value={contactPhone}
                    onChange={(e) => setContactPhone(e.target.value)}
                    placeholder="Phone (e.g., +919876543210)"
                    className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 font-mono text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                  />
                  <input
                    type="text"
                    value={contactAlias}
                    onChange={(e) => setContactAlias(e.target.value)}
                    placeholder="Aliases (e.g., maa, mummy)"
                    className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                  />
                  <div className="flex justify-end gap-2 sm:col-span-3">
                    <button
                      type="button"
                      onClick={() => setShowContactForm(false)}
                      className="min-h-[38px] rounded-xl px-4 text-xs font-medium text-[#525C6E] dark:text-[#93A0B4]"
                    >
                      Cancel
                    </button>
                    <button
                      type="submit"
                      className="min-h-[38px] rounded-xl bg-[#0F5C6E] px-5 text-xs font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                    >
                      Save Contact
                    </button>
                  </div>
                </form>
              )}

              {contacts.length > 0 && (
                <div className="divide-y divide-[#DDE2E8] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white dark:divide-[#283140] dark:border-[#283140] dark:bg-[#151B23]">
                  {contacts.map((c) => {
                    const callHref = buildCallActionLinks(c.name, c.phone)[0].url;
                    const msgLinks = buildMessageActionLinks(c.name, c.phone, "", "sms");
                    return (
                      <div
                        key={c.id}
                        className="flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between"
                      >
                        <div className="min-w-0">
                          <p className="text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
                            {c.name}
                          </p>
                          <p className="mt-0.5 font-mono text-xs tabular-nums text-[#525C6E] dark:text-[#93A0B4]">
                            {c.phone}
                            {c.alias ? ` · ${c.alias}` : ""}
                          </p>
                        </div>
                        <div className="flex flex-wrap items-center gap-2">
                          <a
                            href={callHref}
                            className="inline-flex min-h-[38px] items-center gap-1.5 rounded-lg bg-[#0F5C6E] px-3 text-xs font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                          >
                            <Phone className="h-3.5 w-3.5" />
                            <span>Call</span>
                          </a>
                          <a
                            href={msgLinks[0].url}
                            className="inline-flex min-h-[38px] items-center gap-1.5 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:text-[#E8EEF5] dark:hover:bg-[#1D2530]"
                          >
                            <MessageSquare className="h-3.5 w-3.5" />
                            <span>SMS</span>
                          </a>
                          <a
                            href={msgLinks[1].url}
                            target="_blank"
                            rel="noopener noreferrer"
                            className="inline-flex min-h-[38px] items-center gap-1.5 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:text-[#E8EEF5] dark:hover:bg-[#1D2530]"
                          >
                            <span>WhatsApp</span>
                            <ExternalLink className="h-3 w-3" />
                          </a>
                          <button
                            type="button"
                            onClick={() => onDeleteContact(c.id)}
                            aria-label={`Delete ${c.name}`}
                            className="flex h-[38px] w-[38px] items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] hover:text-red-600 dark:text-[#93A0B4]"
                          >
                            <Trash2 className="h-4 w-4" />
                          </button>
                        </div>
                      </div>
                    );
                  })}
                </div>
              )}
            </section>

            {/* Alarms */}
            <section className="space-y-3 border-t border-[#DDE2E8] pt-6 dark:border-[#283140]">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
                    Alarms
                  </h2>
                  <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
                    Rings with sound while Ankita is open. Use &ldquo;Phone Alarm (.ics)&rdquo; to also save it inside your phone&apos;s Clock/Calendar app.
                  </p>
                </div>
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    onClick={() => playChime(2)}
                    className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                  >
                    <Volume2 className="h-3.5 w-3.5" />
                    <span>Test Sound</span>
                  </button>
                  {notifPerm === "default" && (
                    <button
                      type="button"
                      onClick={() => void requestNotifications()}
                      className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl bg-[#E6F2F4] px-3 text-xs font-medium text-[#0F5C6E] dark:bg-[#132C34] dark:text-[#38A3B8]"
                    >
                      <Bell className="h-3.5 w-3.5" />
                      <span>Enable Alerts</span>
                    </button>
                  )}
                </div>
              </div>

              <form
                onSubmit={handleAlarmSubmit}
                className="flex flex-col gap-2.5 rounded-2xl border border-[#DDE2E8] bg-white p-4 sm:flex-row sm:items-center dark:border-[#283140] dark:bg-[#151B23]"
              >
                <input
                  type="time"
                  required
                  value={alarmTime}
                  onChange={(e) => setAlarmTime(e.target.value)}
                  className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 font-mono text-sm tabular-nums text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                />
                <input
                  type="text"
                  value={alarmLabel}
                  onChange={(e) => setAlarmLabel(e.target.value)}
                  placeholder="Label (e.g., Wake up)"
                  className="min-h-[44px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                />
                <label className="flex min-h-[44px] items-center gap-2 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                  <input
                    type="checkbox"
                    checked={alarmDaily}
                    onChange={(e) => setAlarmDaily(e.target.checked)}
                    className="h-4 w-4 accent-[#0F5C6E]"
                  />
                  <span className="whitespace-nowrap">Daily</span>
                </label>
                <button
                  type="submit"
                  className="min-h-[44px] whitespace-nowrap rounded-xl bg-[#0F5C6E] px-5 text-sm font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                >
                  Set Alarm
                </button>
              </form>

              {alarms.length > 0 && (
                <div className="divide-y divide-[#DDE2E8] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white dark:divide-[#283140] dark:border-[#283140] dark:bg-[#151B23]">
                  {alarms.map((a) => (
                    <div
                      key={a.id}
                      className="flex flex-wrap items-center justify-between gap-3 px-4 py-3"
                    >
                      <div className="min-w-0">
                        <p
                          className={`font-mono text-lg font-semibold tabular-nums ${
                            a.enabled
                              ? "text-[#141923] dark:text-[#E8EEF5]"
                              : "text-[#7C8798] line-through"
                          }`}
                        >
                          {formatTime12h(a.time)}
                        </p>
                        <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
                          {a.label}
                          <span aria-hidden="true"> · </span>
                          {a.repeatDaily ? "Every day" : "Once"}
                          <span aria-hidden="true"> · </span>
                          {a.enabled ? "On" : "Off"}
                        </p>
                      </div>
                      <div className="flex items-center gap-2">
                        <button
                          type="button"
                          onClick={() =>
                            downloadIcsEvent(
                              `Alarm: ${a.label}`,
                              computeNextAlarmTimestamp(a.time),
                              a.repeatDaily
                            )
                          }
                          className="inline-flex min-h-[36px] items-center gap-1 rounded-lg border border-[#DDE2E8] px-2.5 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:text-[#E8EEF5]"
                        >
                          <CalendarPlus className="h-3.5 w-3.5" />
                          <span>Phone (.ics)</span>
                        </button>
                        <button
                          type="button"
                          onClick={() => onToggleAlarm(a.id)}
                          className="min-h-[36px] rounded-lg bg-[#E6F2F4] px-3 text-xs font-medium text-[#0F5C6E] dark:bg-[#132C34] dark:text-[#38A3B8]"
                        >
                          {a.enabled ? "Turn Off" : "Turn On"}
                        </button>
                        <button
                          type="button"
                          onClick={() => onDeleteAlarm(a.id)}
                          aria-label="Delete alarm"
                          className="flex h-9 w-9 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] hover:text-red-600 dark:text-[#93A0B4]"
                        >
                          <Trash2 className="h-4 w-4" />
                        </button>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </section>

            {/* Reminders */}
            <section className="space-y-3 border-t border-[#DDE2E8] pt-6 dark:border-[#283140]">
              <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
                Reminders
              </h2>

              <form
                onSubmit={handleReminderSubmit}
                className="flex flex-col gap-2.5 rounded-2xl border border-[#DDE2E8] bg-white p-4 sm:flex-row dark:border-[#283140] dark:bg-[#151B23]"
              >
                <input
                  type="text"
                  required
                  value={reminderTitle}
                  onChange={(e) => setReminderTitle(e.target.value)}
                  placeholder="Remind me to... (e.g., Revise Chapter 4)"
                  className="min-h-[44px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                />
                <input
                  type="datetime-local"
                  required
                  value={reminderWhen}
                  onChange={(e) => setReminderWhen(e.target.value)}
                  className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 font-mono text-xs tabular-nums text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                />
                <button
                  type="submit"
                  className="min-h-[44px] whitespace-nowrap rounded-xl bg-[#0F5C6E] px-5 text-sm font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                >
                  Add
                </button>
              </form>

              {reminders.length > 0 && (
                <div className="divide-y divide-[#DDE2E8] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white dark:divide-[#283140] dark:border-[#283140] dark:bg-[#151B23]">
                  {reminders.map((r) => (
                    <div
                      key={r.id}
                      className="flex flex-wrap items-center justify-between gap-3 px-4 py-3"
                    >
                      <button
                        type="button"
                        onClick={() => onToggleReminder(r.id)}
                        className="flex min-w-0 flex-1 items-center gap-3 text-left"
                      >
                        <span
                          className={`flex h-6 w-6 shrink-0 items-center justify-center rounded-lg border ${
                            r.completed
                              ? "border-[#0F5C6E] bg-[#0F5C6E] text-white dark:border-[#38A3B8] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                              : "border-[#B8C2CF] dark:border-[#3B475A]"
                          }`}
                        >
                          {r.completed && <Check className="h-3.5 w-3.5 stroke-[2.5]" />}
                        </span>
                        <div className="min-w-0">
                          <p
                            className={`truncate text-sm font-medium ${
                              r.completed
                                ? "text-[#525C6E] line-through dark:text-[#748298]"
                                : "text-[#141923] dark:text-[#E8EEF5]"
                            }`}
                          >
                            {r.title}
                          </p>
                          <p className="font-mono text-xs tabular-nums text-[#525C6E] dark:text-[#93A0B4]">
                            {new Date(r.dueAt).toLocaleString([], {
                              weekday: "short",
                              month: "short",
                              day: "numeric",
                              hour: "2-digit",
                              minute: "2-digit",
                            })}
                          </p>
                        </div>
                      </button>

                      <div className="flex items-center gap-1.5">
                        <button
                          type="button"
                          onClick={() => downloadIcsEvent(r.title, r.dueAt, false)}
                          className="inline-flex min-h-[36px] items-center gap-1 rounded-lg border border-[#DDE2E8] px-2.5 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:text-[#E8EEF5]"
                        >
                          <CalendarPlus className="h-3.5 w-3.5" />
                          <span>Calendar (.ics)</span>
                        </button>
                        <button
                          type="button"
                          onClick={() => onDeleteReminder(r.id)}
                          aria-label="Delete reminder"
                          className="flex h-9 w-9 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] hover:text-red-600 dark:text-[#93A0B4]"
                        >
                          <Trash2 className="h-4 w-4" />
                        </button>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </section>

            {/* Honest Browser Capabilities Note */}
            <section className="rounded-2xl border border-[#DDE2E8] bg-white p-4 text-xs leading-relaxed text-[#525C6E] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#93A0B4]">
              <strong className="font-semibold text-[#141923] dark:text-[#E8EEF5]">
                How phone actions work safely in a browser:
              </strong>{" "}
              Calling and SMS open your phone&apos;s native dialer or messaging app with one confirmation tap. Alarms and reminders ring live while Ankita is open, and exporting a <code className="font-mono">.ics</code> file saves them to your phone&apos;s native Calendar/Alarm app so they ring even when the screen is locked. Hardware switches like Wi-Fi, brightness, and flashlight are controlled by your phone&apos;s quick settings.
            </section>
          </div>
        )}

        {section === "resources" && (
          <section className="space-y-4">
            <div className="flex items-center gap-1.5 overflow-x-auto pb-1 subtle-scroll">
              {CATEGORIES.map((cat) => (
                <button
                  key={cat}
                  type="button"
                  onClick={() => setCategory(cat)}
                  className={`min-h-[38px] shrink-0 whitespace-nowrap rounded-lg px-3 py-1.5 text-xs font-medium transition-colors ${
                    category === cat
                      ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                      : "border border-[#DDE2E8] bg-white text-[#525C6E] hover:text-[#141923] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#93A0B4]"
                  }`}
                >
                  {cat}
                </button>
              ))}
            </div>

            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              {filteredResources.map((res) => (
                <a
                  key={res.id}
                  href={res.url}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="flex flex-col justify-between rounded-2xl border border-[#DDE2E8] bg-white p-4 transition-colors hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#151B23] dark:hover:border-[#38A3B8]"
                >
                  <div>
                    <div className="flex items-start justify-between gap-2">
                      <h2 className="text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
                        {res.name}
                      </h2>
                      <ExternalLink className="h-4 w-4 shrink-0 text-[#525C6E] dark:text-[#93A0B4]" />
                    </div>
                    <p className="mt-1.5 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                      {res.description}
                    </p>
                  </div>
                  <p className="mt-3 text-xs text-[#0F5C6E] dark:text-[#38A3B8]">
                    Free · {res.bandwidth} · {res.category}
                  </p>
                </a>
              ))}
            </div>
          </section>
        )}

        {section === "commands" && (
          <div className="space-y-8">
            <section className="space-y-3">
              <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
                One-Command Controls
              </h2>
              <div className="divide-y divide-[#DDE2E8] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white dark:divide-[#283140] dark:border-[#283140] dark:bg-[#151B23]">
                {COMMAND_HELP_ITEMS.map((item) => {
                  const runnable = item.command
                    .replace(/<[^>]+>/g, "")
                    .split("/")[0]
                    .trim();
                  const canQuickRun =
                    !item.command.includes("<") &&
                    !item.command.includes("...");
                  return (
                    <div
                      key={item.command}
                      className="flex items-center justify-between gap-3 px-4 py-3"
                    >
                      <div className="min-w-0">
                        <p className="font-mono text-xs font-medium text-[#0F5C6E] dark:text-[#38A3B8]">
                          {item.command}
                        </p>
                        <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                          {item.description}
                        </p>
                      </div>
                      {canQuickRun && (
                        <button
                          type="button"
                          onClick={() => onRunCommand(runnable)}
                          className="inline-flex min-h-[36px] shrink-0 items-center gap-1 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:text-[#E8EEF5] dark:hover:bg-[#1D2530]"
                        >
                          <Play className="h-3 w-3" />
                          <span>Run</span>
                        </button>
                      )}
                    </div>
                  );
                })}
              </div>
            </section>

            {/* Offline Quick Notes */}
            <section className="space-y-3 border-t border-[#DDE2E8] pt-6 dark:border-[#283140]">
              <div className="flex items-center justify-between">
                <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
                  Offline Quick Notes (<span className="tabular-nums">{notes.length}</span>)
                </h2>
                <button
                  type="button"
                  onClick={onExportAll}
                  className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3.5 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                >
                  <Download className="h-3.5 w-3.5" />
                  <span>Export All (.txt)</span>
                </button>
              </div>

              <form onSubmit={handleNoteSubmit} className="flex gap-2">
                <input
                  type="text"
                  value={noteInput}
                  onChange={(e) => setNoteInput(e.target.value)}
                  placeholder="Write a quick note, formula, or reminder..."
                  className="min-h-[44px] flex-1 rounded-xl border border-[#DDE2E8] bg-white px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                />
                <button
                  type="submit"
                  className="min-h-[44px] whitespace-nowrap rounded-xl bg-[#0F5C6E] px-4 text-sm font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                >
                  Save
                </button>
              </form>

              {notes.length === 0 ? (
                <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
                  No notes saved yet. You can also save notes from Chat by typing{" "}
                  <code className="font-mono text-[#0F5C6E] dark:text-[#38A3B8]">
                    note Revise Ohm&apos;s Law
                  </code>
                  .
                </p>
              ) : (
                <div className="divide-y divide-[#DDE2E8] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white dark:divide-[#283140] dark:border-[#283140] dark:bg-[#151B23]">
                  {notes.map((n) => (
                    <div
                      key={n.id}
                      className="flex items-start justify-between gap-3 px-4 py-3"
                    >
                      <div className="min-w-0">
                        <p className="text-sm text-[#141923] dark:text-[#E8EEF5]">
                          {n.text}
                        </p>
                        <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                          {new Date(n.createdAt).toLocaleDateString()}
                        </p>
                      </div>
                      <button
                        type="button"
                        onClick={() => onDeleteNote(n.id)}
                        aria-label="Delete note"
                        className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] hover:text-red-600 dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
                      >
                        <Trash2 className="h-4 w-4" />
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </section>

            {/* Explicit Memory Layers & Auditable Action Log */}
            <section className="space-y-3 border-t border-[#DDE2E8] pt-6 dark:border-[#283140]">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
                    Agent Memory &amp; Action Log (<span className="tabular-nums">{actionLog.length}</span>)
                  </h2>
                  <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
                    Auditable record of actions, verification status, and the 3 memory layers shared with Agent mode.
                  </p>
                </div>
                {actionLog.length > 0 && (
                  <div className="flex items-center gap-2">
                    {confirmClearLog ? (
                      <>
                        <button
                          type="button"
                          onClick={() => setConfirmClearLog(false)}
                          className="min-h-[36px] rounded-lg px-2.5 text-xs font-medium text-[#525C6E] dark:text-[#93A0B4]"
                        >
                          Cancel
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            onClearActionLog();
                            setConfirmClearLog(false);
                          }}
                          className="min-h-[36px] rounded-lg bg-red-600 px-3 text-xs font-medium text-white hover:bg-red-700"
                        >
                          Confirm Clear
                        </button>
                      </>
                    ) : (
                      <button
                        type="button"
                        onClick={() => setConfirmClearLog(true)}
                        className="min-h-[36px] rounded-lg border border-[#DDE2E8] bg-white px-3 text-xs font-medium text-[#525C6E] hover:text-red-600 dark:border-[#283140] dark:bg-[#151B23] dark:text-[#93A0B4]"
                      >
                        Clear Log
                      </button>
                    )}
                  </div>
                )}
              </div>

              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
                <div className="rounded-xl border border-[#DDE2E8] bg-white p-3 dark:border-[#283140] dark:bg-[#151B23]">
                  <p className="text-[11px] font-semibold text-[#0F5C6E] dark:text-[#38A3B8]">
                    Session State
                  </p>
                  <p className="mt-1 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                    {memorySummary.sessionState}
                  </p>
                </div>
                <div className="rounded-xl border border-[#DDE2E8] bg-white p-3 dark:border-[#283140] dark:bg-[#151B23]">
                  <p className="text-[11px] font-semibold text-[#0F5C6E] dark:text-[#38A3B8]">
                    Long-Term Recall
                  </p>
                  <p className="mt-1 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                    {memorySummary.longTermRecall}
                  </p>
                </div>
                <div className="rounded-xl border border-[#DDE2E8] bg-white p-3 dark:border-[#283140] dark:bg-[#151B23]">
                  <p className="text-[11px] font-semibold text-[#0F5C6E] dark:text-[#38A3B8]">
                    Operational Memory
                  </p>
                  <p className="mt-1 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                    {memorySummary.operationalMemory}
                  </p>
                </div>
              </div>

              {actionLog.length === 0 ? (
                <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
                  No actions logged yet. Run a command, automation, or Talk Live tool to record timestamp, input/output summary, and verification status here.
                </p>
              ) : (
                <div className="max-h-[320px] divide-y divide-[#DDE2E8] overflow-y-auto rounded-2xl border border-[#DDE2E8] bg-white subtle-scroll dark:divide-[#283140] dark:border-[#283140] dark:bg-[#151B23]">
                  {actionLog.slice(0, 40).map((entry) => (
                    <div key={entry.id} className="space-y-1 px-4 py-3 text-xs">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span className="font-mono font-semibold text-[#141923] dark:text-[#E8EEF5]">
                          {entry.tool}
                        </span>
                        <span className="font-mono text-[11px] tabular-nums text-[#525C6E] dark:text-[#93A0B4]">
                          {new Date(entry.timestamp).toLocaleTimeString([], {
                            hour: "2-digit",
                            minute: "2-digit",
                            second: "2-digit",
                          })}
                          {" · "}
                          {entry.status}
                          {" · "}
                          {entry.reversible ? "reversible" : "confirmable"}
                        </span>
                      </div>
                      <p className="text-[#525C6E] dark:text-[#93A0B4]">
                        In: {entry.inputSummary} → Out: {entry.outputSummary}
                      </p>
                      <p className="text-[11px] text-[#6B7689] dark:text-[#7C8798]">
                        Rationale: {entry.rationale}
                      </p>
                    </div>
                  ))}
                </div>
              )}
            </section>

            {/* Open Source & Privacy Note */}
            <section className="space-y-2 border-t border-[#DDE2E8] pt-6 dark:border-[#283140]">
              <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
                Open Standards & Privacy
              </h2>
              <p className="text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                Ankita is built with standard open-source web tools (React, TypeScript, Express, Tailwind CSS, Web Audio, and Web Speech APIs). Your contacts, alarms, reminders, notes, flashcards, weak topics, action log, and timetable stay saved locally on your device. If you ever want a fully offline local AI on a laptop later, you can reuse the same Ankita prompt with tools like Ollama or LM Studio.
              </p>
            </section>
          </div>
        )}
      </div>
    </div>
  );
}
