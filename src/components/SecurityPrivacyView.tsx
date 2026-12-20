import React, { useState } from "react";
import {
  AlertOctagon,
  Download,
  EyeOff,
  Lock,
  Plug,
  Shield,
  Trash2,
  Unlock,
} from "lucide-react";
import { DEFAULT_PLUGINS, type ManagedPlugin } from "../lib/systemAgents";
import type {
  ActionLogEntry,
  AppConnector,
  AppPreferences,
  SecurityPermissions,
} from "../types";

interface SecurityPrivacyViewProps {
  prefs: AppPreferences;
  actionLog: ActionLogEntry[];
  apps: AppConnector[];
  onUpdatePrefs: (patch: Partial<AppPreferences>) => void;
  onUpdatePermission: (key: keyof SecurityPermissions, value: boolean) => void;
  onEmergencyStop: () => void;
  onClearActionLog: () => void;
  onExportBackup: () => void;
  onNotify: (msg: string) => void;
}

const PERMISSION_LABELS: Array<{
  key: keyof SecurityPermissions;
  title: string;
  desc: string;
}> = [
  { key: "microphone", title: "Microphone & Live Voice", desc: "Allow voice commands, Talk Live, and wake-word detection." },
  { key: "screenCapture", title: "Screen Capture & Vision", desc: "Allow authorized getDisplayMedia screen sharing in Vision Lab." },
  { key: "notifications", title: "Alerts & Notifications", desc: "Allow browser notifications for due alarms and reminders." },
  { key: "webSearch", title: "Live Internet Research", desc: "Allow Google Search grounding and URL summarization." },
  { key: "automations", title: "Automated Workflows", desc: "Allow scheduled/conditional IF/ELSE routines to execute." },
  { key: "webhooks", title: "External Webhooks", desc: "Allow user-configured HTTPS MacroDroid/IFTTT webhook triggers." },
  { key: "memoryWrite", title: "Personal Memory Writes", desc: "Allow saving new facts, preferences, and learned rules." },
];

async function hashPin(pin: string): Promise<string> {
  const data = new TextEncoder().encode(`ankita-lock:${pin}`);
  const digest = await crypto.subtle.digest("SHA-256", data);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

export function SecurityPrivacyView({
  prefs,
  actionLog,
  apps,
  onUpdatePrefs,
  onUpdatePermission,
  onEmergencyStop,
  onClearActionLog,
  onExportBackup,
  onNotify,
}: SecurityPrivacyViewProps) {
  const [section, setSection] = useState<"security" | "logs" | "integrations">("security");
  const [pinDraft, setPinDraft] = useState("");
  const [plugins, setPlugins] = useState<ManagedPlugin[]>(DEFAULT_PLUGINS);
  const [customPluginName, setCustomPluginName] = useState("");
  const [customPluginUrl, setCustomPluginUrl] = useState("");

  const perms: SecurityPermissions = prefs.permissions ?? {
    microphone: true,
    screenCapture: true,
    notifications: true,
    webSearch: true,
    automations: true,
    webhooks: true,
    memoryWrite: true,
  };

  const handleSetPin = async (e: React.FormEvent) => {
    e.preventDefault();
    const clean = pinDraft.trim();
    if (clean.length < 4) {
      onNotify("Enter at least 4 digits for the local privacy lock.");
      return;
    }
    const hashed = await hashPin(clean);
    onUpdatePrefs({ lockPinHash: hashed });
    setPinDraft("");
    onNotify("Local privacy PIN saved (SHA-256 hashed).");
  };

  const handleAddPlugin = (e: React.FormEvent) => {
    e.preventDefault();
    const name = customPluginName.trim();
    if (!name) return;
    setPlugins((prev) => [
      ...prev,
      {
        id: `plg-${Date.now()}`,
        name,
        kind: "MCP Server",
        description: customPluginUrl.trim() || "Custom authorized tool endpoint",
        endpoint: customPluginUrl.trim() || undefined,
        enabled: true,
      },
    ]);
    setCustomPluginName("");
    setCustomPluginUrl("");
    onNotify(`Added plugin: ${name}`);
  };

  return (
    <div className="h-full overflow-y-auto bg-[#F6F7F9] px-4 py-6 subtle-scroll dark:bg-[#05070D] sm:px-6 lg:px-8">
      <div className="mx-auto max-w-6xl space-y-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
          <div>
            <h1 className="font-display text-2xl font-semibold tracking-tight text-[#141923] dark:text-[#EDF2FA]">
              Security, Privacy &amp; Integrations
            </h1>
            <p className="mt-1 text-sm text-[#525C6E] dark:text-[#94A3B8]">
              User-granted permissions, approval gates, private mode, emergency stop, audit logs, and MCP/plugin slots.
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={onEmergencyStop}
              className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl bg-rose-600 px-4 text-xs font-semibold text-white hover:bg-rose-700 whitespace-nowrap"
            >
              <AlertOctagon className="h-4 w-4" />
              <span>Emergency Stop</span>
            </button>
          </div>
        </div>

        <div className="inline-flex rounded-xl border border-[#DDE2E8] bg-white p-1 dark:border-[#1E2940] dark:bg-[#0B101B]">
          {(
            [
              ["security", "Permissions & Privacy"],
              ["logs", `Activity Log (${actionLog.length})`],
              ["integrations", "Connected Apps & MCP"],
            ] as const
          ).map(([id, label]) => (
            <button
              key={id}
              type="button"
              onClick={() => setSection(id)}
              className={`min-h-[38px] whitespace-nowrap rounded-lg px-3.5 text-xs font-medium ${
                section === id
                  ? "bg-[#0F5C6E] text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
              }`}
            >
              {label}
            </button>
          ))}
        </div>

        {section === "security" && (
          <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
            <section className="space-y-4 rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <div className="flex items-center gap-2">
                <Shield className="h-4 w-4 text-[#0F5C6E] dark:text-[#22D3EE]" />
                <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Granular Permissions
                </h2>
              </div>
              <div className="divide-y divide-[#EDF0F4] dark:divide-[#1E2940]">
                {PERMISSION_LABELS.map((item) => {
                  const enabled = perms[item.key];
                  return (
                    <div key={item.key} className="flex items-center justify-between gap-4 py-3">
                      <div>
                        <p className="text-xs font-medium text-[#141923] dark:text-[#EDF2FA]">
                          {item.title}
                        </p>
                        <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                          {item.desc}
                        </p>
                      </div>
                      <button
                        type="button"
                        onClick={() => onUpdatePermission(item.key, !enabled)}
                        className={`min-h-[32px] w-14 shrink-0 rounded-lg text-xs font-semibold transition-colors ${
                          enabled
                            ? "bg-[#0F5C6E] text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                            : "bg-[#EDF0F4] text-[#525C6E] dark:bg-[#121A2B] dark:text-[#94A3B8]"
                        }`}
                      >
                        {enabled ? "On" : "Off"}
                      </button>
                    </div>
                  );
                })}
              </div>
            </section>

            <section className="space-y-4 rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Privacy &amp; Safety Controls
              </h2>

              <div className="divide-y divide-[#EDF0F4] dark:divide-[#1E2940]">
                <div className="flex items-center justify-between gap-4 py-3">
                  <div>
                    <p className="text-xs font-medium text-[#141923] dark:text-[#EDF2FA]">
                      Private Mode
                    </p>
                    <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                      Pause saving new chat logs and memories while enabled.
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() => onUpdatePrefs({ privateMode: !prefs.privateMode })}
                    className={`min-h-[32px] w-14 shrink-0 rounded-lg text-xs font-semibold ${
                      prefs.privateMode
                        ? "bg-amber-600 text-white"
                        : "bg-[#EDF0F4] text-[#525C6E] dark:bg-[#121A2B] dark:text-[#94A3B8]"
                    }`}
                  >
                    {prefs.privateMode ? "On" : "Off"}
                  </button>
                </div>

                <div className="flex items-center justify-between gap-4 py-3">
                  <div>
                    <p className="text-xs font-medium text-[#141923] dark:text-[#EDF2FA]">
                      Sensitive-Screen Blur
                    </p>
                    <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                      Obscures workspace text when switching tabs or presenting.
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() => onUpdatePrefs({ sensitiveBlur: !prefs.sensitiveBlur })}
                    className={`inline-flex min-h-[32px] w-14 shrink-0 items-center justify-center rounded-lg text-xs font-semibold ${
                      prefs.sensitiveBlur
                        ? "bg-[#7C3AED] text-white"
                        : "bg-[#EDF0F4] text-[#525C6E] dark:bg-[#121A2B] dark:text-[#94A3B8]"
                    }`}
                  >
                    {prefs.sensitiveBlur ? <EyeOff className="h-3.5 w-3.5" /> : "Off"}
                  </button>
                </div>

                <div className="flex items-center justify-between gap-4 py-3">
                  <div>
                    <p className="text-xs font-medium text-[#141923] dark:text-[#EDF2FA]">
                      Require Approval for Sensitive Actions
                    </p>
                    <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                      Ask before external webhooks, calls, SMS, or destructive steps.
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() =>
                      onUpdatePrefs({
                        requireApprovalForSensitive: prefs.requireApprovalForSensitive === false,
                      })
                    }
                    className={`min-h-[32px] w-14 shrink-0 rounded-lg text-xs font-semibold ${
                      prefs.requireApprovalForSensitive !== false
                        ? "bg-[#0F5C6E] text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                        : "bg-[#EDF0F4] text-[#525C6E] dark:bg-[#121A2B] dark:text-[#94A3B8]"
                    }`}
                  >
                    {prefs.requireApprovalForSensitive !== false ? "On" : "Off"}
                  </button>
                </div>

                <div className="flex items-center justify-between gap-4 py-3">
                  <div>
                    <p className="text-xs font-medium text-[#141923] dark:text-[#EDF2FA]">
                      Show AI Execution Pipeline Trace
                    </p>
                    <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                      Display Understanding → Plan → Tools → Verify stages on chat replies.
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() =>
                      onUpdatePrefs({ showPipelineTrace: prefs.showPipelineTrace === false })
                    }
                    className={`min-h-[32px] w-14 shrink-0 rounded-lg text-xs font-semibold ${
                      prefs.showPipelineTrace !== false
                        ? "bg-[#0F5C6E] text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                        : "bg-[#EDF0F4] text-[#525C6E] dark:bg-[#121A2B] dark:text-[#94A3B8]"
                    }`}
                  >
                    {prefs.showPipelineTrace !== false ? "On" : "Off"}
                  </button>
                </div>
              </div>

              {/* Local Privacy PIN Lock */}
              <div className="rounded-xl border border-[#EDF0F4] bg-[#F6F7F9] p-3.5 dark:border-[#1E2940] dark:bg-[#05070D]">
                <div className="flex items-center justify-between">
                  <span className="inline-flex items-center gap-1.5 text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                    {prefs.lockPinHash ? <Lock className="h-3.5 w-3.5 text-[#22D3EE]" /> : <Unlock className="h-3.5 w-3.5 text-[#94A3B8]" />}
                    Local Privacy Lock PIN
                  </span>
                  {prefs.lockPinHash && (
                    <button
                      type="button"
                      onClick={() => {
                        onUpdatePrefs({ lockPinHash: undefined });
                        onNotify("Local PIN lock removed");
                      }}
                      className="text-xs text-rose-500 hover:underline"
                    >
                      Remove
                    </button>
                  )}
                </div>
                <form onSubmit={(e) => void handleSetPin(e)} className="mt-2.5 flex gap-2">
                  <input
                    type="password"
                    inputMode="numeric"
                    value={pinDraft}
                    onChange={(e) => setPinDraft(e.target.value)}
                    placeholder={prefs.lockPinHash ? "Change PIN..." : "Set 4+ digit PIN"}
                    className="min-h-[36px] flex-1 rounded-lg border border-[#DDE2E8] bg-white px-3 text-xs text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
                  />
                  <button
                    type="submit"
                    className="min-h-[36px] rounded-lg bg-[#0F5C6E] px-3 text-xs font-medium text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                  >
                    Save
                  </button>
                </form>
                <p className="mt-2 text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  Gemini API keys stay strictly server-side inside environment secrets and are never exposed in client code.
                </p>
              </div>

              <button
                type="button"
                onClick={onExportBackup}
                className="inline-flex min-h-[40px] w-full items-center justify-center gap-2 rounded-xl border border-[#DDE2E8] text-xs font-medium text-[#141923] hover:border-[#0F5C6E] dark:border-[#1E2940] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE]"
              >
                <Download className="h-3.5 w-3.5" />
                <span>Export Full Encrypted-Ready JSON Backup</span>
              </button>
            </section>
          </div>
        )}

        {section === "logs" && (
          <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
            <div className="flex items-center justify-between">
              <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Real Activity Audit Log
              </h2>
              {actionLog.length > 0 && (
                <button
                  type="button"
                  onClick={onClearActionLog}
                  className="inline-flex items-center gap-1 text-xs font-medium text-rose-500 hover:underline"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                  <span>Clear Log</span>
                </button>
              )}
            </div>
            {actionLog.length === 0 ? (
              <p className="py-10 text-center text-xs text-[#525C6E] dark:text-[#94A3B8]">
                No tool executions logged yet. Actions performed by Ankita will appear here.
              </p>
            ) : (
              <div className="mt-4 overflow-x-auto">
                <table className="w-full text-left text-xs">
                  <thead>
                    <tr className="border-b border-[#EDF0F4] text-[#525C6E] dark:border-[#1E2940] dark:text-[#94A3B8]">
                      <th className="py-2 pr-3 font-medium">Time</th>
                      <th className="py-2 pr-3 font-medium">Tool</th>
                      <th className="py-2 pr-3 font-medium">Action / Output</th>
                      <th className="py-2 font-medium">Status</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#EDF0F4] dark:divide-[#1E2940]">
                    {actionLog.slice(0, 50).map((entry) => (
                      <tr key={entry.id}>
                        <td className="py-2.5 pr-3 font-mono whitespace-nowrap tabular-nums text-[#525C6E] dark:text-[#94A3B8]">
                          {new Date(entry.timestamp).toLocaleTimeString([], {
                            hour: "2-digit",
                            minute: "2-digit",
                            second: "2-digit",
                          })}
                        </td>
                        <td className="py-2.5 pr-3 font-mono text-[#141923] dark:text-[#EDF2FA]">
                          {entry.tool}
                        </td>
                        <td className="max-w-md truncate py-2.5 pr-3 text-[#525C6E] dark:text-[#CBD5E1]">
                          {entry.outputSummary || entry.inputSummary}
                        </td>
                        <td
                          className={`py-2.5 font-medium capitalize ${
                            entry.status === "ok"
                              ? "text-emerald-600 dark:text-emerald-400"
                              : entry.status === "error"
                              ? "text-rose-600 dark:text-rose-400"
                              : "text-amber-600 dark:text-amber-400"
                          }`}
                        >
                          {entry.status}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </section>
        )}

        {section === "integrations" && (
          <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
            <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <div className="flex items-center gap-2">
                <Plug className="h-4 w-4 text-[#7C3AED] dark:text-[#C084FC]" />
                <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Plugins, Custom Skills &amp; MCP Registry
                </h2>
              </div>
              <div className="mt-4 space-y-2.5">
                {plugins.map((plg) => (
                  <div
                    key={plg.id}
                    className="flex items-center justify-between gap-3 rounded-xl border border-[#EDF0F4] p-3 dark:border-[#1E2940]"
                  >
                    <div className="min-w-0">
                      <p className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                        {plg.name}{" "}
                        <span className="font-normal text-[#525C6E] dark:text-[#94A3B8]">
                          · {plg.kind}
                        </span>
                      </p>
                      <p className="truncate text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                        {plg.description}
                      </p>
                    </div>
                    <button
                      type="button"
                      onClick={() =>
                        setPlugins((prev) =>
                          prev.map((p) => (p.id === plg.id ? { ...p, enabled: !p.enabled } : p))
                        )
                      }
                      className={`min-h-[30px] w-14 shrink-0 rounded-lg text-xs font-semibold ${
                        plg.enabled
                          ? "bg-[#0F5C6E] text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                          : "bg-[#EDF0F4] text-[#525C6E] dark:bg-[#121A2B] dark:text-[#94A3B8]"
                      }`}
                    >
                      {plg.enabled ? "On" : "Off"}
                    </button>
                  </div>
                ))}
              </div>
              <form onSubmit={handleAddPlugin} className="mt-4 flex flex-col gap-2 sm:flex-row">
                <input
                  type="text"
                  value={customPluginName}
                  onChange={(e) => setCustomPluginName(e.target.value)}
                  placeholder="Custom MCP / Skill name"
                  className="min-h-[38px] flex-1 rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs text-[#141923] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
                />
                <input
                  type="url"
                  value={customPluginUrl}
                  onChange={(e) => setCustomPluginUrl(e.target.value)}
                  placeholder="https://endpoint (optional)"
                  className="min-h-[38px] flex-1 rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs text-[#141923] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
                />
                <button
                  type="submit"
                  className="min-h-[38px] rounded-lg bg-[#0F5C6E] px-3.5 text-xs font-medium text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                >
                  Add
                </button>
              </form>
            </section>

            <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Connected Apps ({apps.length})
              </h2>
              <p className="mt-1 text-xs text-[#525C6E] dark:text-[#94A3B8]">
                Google Search grounding is live. Gmail, Drive, Calendar, Docs, and Sheets open via secure official web links until Workspace OAuth is authorized.
              </p>
              <div className="mt-4 grid grid-cols-2 gap-2">
                {apps.slice(0, 12).map((app) => (
                  <a
                    key={app.id}
                    href={app.url}
                    target={app.external ? "_blank" : undefined}
                    rel={app.external ? "noopener noreferrer" : undefined}
                    className="rounded-xl border border-[#EDF0F4] px-3 py-2 text-xs transition-colors hover:border-[#0F5C6E] dark:border-[#1E2940] dark:hover:border-[#22D3EE]"
                  >
                    <p className="truncate font-medium text-[#141923] dark:text-[#EDF2FA]">
                      {app.name}
                    </p>
                    <p className="truncate text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                      {app.category}
                    </p>
                  </a>
                ))}
              </div>
            </section>
          </div>
        )}
      </div>
    </div>
  );
}
