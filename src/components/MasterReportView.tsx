import React, { useEffect, useState } from "react";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import {
  Activity,
  Download,
  Loader2,
  RefreshCw,
  Sparkles,
} from "lucide-react";
import { apiFetch } from "../lib/api";
import {
  collectRealDeviceMetrics,
  formatBytes,
  formatDuration,
  type RealDeviceMetrics,
} from "../lib/deviceMetrics";
import type {
  ActionLogEntry,
  AlarmItem,
  AppConnector,
  AutomationRoutine,
  Flashcard,
  MemoryItem,
  QuickNote,
  ReminderItem,
  TimetableBlock,
} from "../types";

interface MasterReportViewProps {
  language?: string;
  memories: MemoryItem[];
  notes: QuickNote[];
  reminders: ReminderItem[];
  alarms: AlarmItem[];
  flashcards: Flashcard[];
  timetable: TimetableBlock[];
  automations: AutomationRoutine[];
  apps: AppConnector[];
  actionLog: ActionLogEntry[];
  onNotify: (msg: string) => void;
}

export function MasterReportView({
  language = "english",
  memories,
  notes,
  reminders,
  alarms,
  flashcards,
  timetable,
  automations,
  apps,
  actionLog,
  onNotify,
}: MasterReportViewProps) {
  const [metrics, setMetrics] = useState<RealDeviceMetrics | null>(null);
  const [loadingMetrics, setLoadingMetrics] = useState(false);
  const [briefing, setBriefing] = useState("");
  const [synthesizing, setSynthesizing] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const refreshReport = async () => {
    setLoadingMetrics(true);
    setError(null);
    try {
      const m = await collectRealDeviceMetrics();
      setMetrics(m);
    } finally {
      setLoadingMetrics(false);
    }
  };

  useEffect(() => {
    void refreshReport();
  }, []);

  const buildSnapshotObject = (m: RealDeviceMetrics) => ({
    capturedAt: new Date(m.capturedAt).toISOString(),
    device: {
      battery: m.battery,
      storage: {
        supported: m.storage.supported,
        usage: formatBytes(m.storage.usageBytes),
        quota: formatBytes(m.storage.quotaBytes),
        percentUsed: m.storage.percentUsed,
        localStorageBytes: m.storage.localStorageBytes,
      },
      memoryGb: m.memoryGb,
      cpuCores: m.cpuCores,
      network: m.network,
      screen: m.screen,
      platform: m.system.platform,
      timezone: m.system.timezone,
      sessionDurationSec: m.system.sessionDurationSec,
    },
    workspace: {
      pendingReminders: reminders.filter((r) => !r.completed).map((r) => r.title),
      completedReminders: reminders.filter((r) => r.completed).length,
      activeAlarms: alarms.filter((a) => a.enabled).map((a) => `${a.time} (${a.label})`),
      notesCount: notes.length,
      memoriesCount: memories.length,
      flashcardsDue: flashcards.filter((c) => c.nextReviewAt <= Date.now()).length,
      timetableTotal: timetable.length,
      timetableCompleted: timetable.filter((t) => t.completed).length,
      automationsTotal: automations.length,
      automationsPaused: automations.filter((a) => a.paused).length,
      connectedAppsCount: apps.length,
      recentLogErrors: actionLog.filter((l) => l.status === "error").length,
      recentLogTotal: actionLog.length,
    },
    unavailableNativeMetrics: m.unavailableNativeMetrics,
  });

  const handleSynthesize = async () => {
    setSynthesizing(true);
    setError(null);
    try {
      const m = await collectRealDeviceMetrics();
      setMetrics(m);
      const res = await apiFetch("/api/report/synthesize", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          snapshot: buildSnapshotObject(m),
          language,
        }),
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.error || "Failed to generate AI briefing.");
      setBriefing(String(data.briefing || ""));
      onNotify("Master report synthesized from real data.");
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not synthesize report.");
    } finally {
      setSynthesizing(false);
    }
  };

  const handleExport = (format: "json" | "md") => {
    if (!metrics) return;
    const snap = buildSnapshotObject(metrics);
    const stamp = new Date().toISOString().slice(0, 10);
    if (format === "json") {
      const blob = new Blob([JSON.stringify({ ...snap, briefing }, null, 2)], {
        type: "application/json;charset=utf-8",
      });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = `ankita-master-report-${stamp}.json`;
      a.click();
      URL.revokeObjectURL(url);
      onNotify("Exported JSON report");
      return;
    }
    const md = [
      `# ANKITA Real-Time Master Report (${stamp})`,
      "",
      `Generated: ${new Date(metrics.capturedAt).toLocaleString()}`,
      "",
      "## Device Measurements (Real Browser APIs)",
      `- Battery: ${metrics.battery.supported && metrics.battery.levelPercent !== null ? `${metrics.battery.levelPercent}% (${metrics.battery.charging ? "charging" : "discharging"})` : "Unavailable in browser"}`,
      `- Storage: ${metrics.storage.supported ? `${formatBytes(metrics.storage.usageBytes)} / ${formatBytes(metrics.storage.quotaBytes)}` : "Unavailable"} (localStorage: ${formatBytes(metrics.storage.localStorageBytes)})`,
      `- Memory (approx): ${metrics.memoryGb !== null ? `${metrics.memoryGb} GB` : "Unavailable"}`,
      `- CPU logical cores: ${metrics.cpuCores ?? "Unavailable"}`,
      `- Network: ${metrics.network.online ? "Online" : "Offline"}${metrics.network.effectiveType ? ` (${metrics.network.effectiveType})` : ""}`,
      `- Screen: ${metrics.screen.width}x${metrics.screen.height} @ ${metrics.screen.pixelRatio}x`,
      `- Session duration: ${formatDuration(metrics.system.sessionDurationSec)}`,
      "",
      "## Workspace Summary",
      `- Pending reminders: ${snap.workspace.pendingReminders.length}`,
      `- Active alarms: ${snap.workspace.activeAlarms.length}`,
      `- Memories saved: ${snap.workspace.memoriesCount}`,
      `- Notes saved: ${snap.workspace.notesCount}`,
      `- Flashcards due: ${snap.workspace.flashcardsDue}`,
      `- Timetable completed: ${snap.workspace.timetableCompleted}/${snap.workspace.timetableTotal}`,
      `- Automations active: ${snap.workspace.automationsTotal - snap.workspace.automationsPaused}/${snap.workspace.automationsTotal}`,
      "",
      briefing ? `## AI Executive Briefing\n\n${briefing}` : "",
    ].join("\n");
    const blob = new Blob([md], { type: "text/markdown;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `ankita-master-report-${stamp}.md`;
    a.click();
    URL.revokeObjectURL(url);
    onNotify("Exported Markdown report");
  };

  return (
    <div className="h-full overflow-y-auto bg-[#F6F7F9] px-4 py-6 subtle-scroll dark:bg-[#05070D] sm:px-6 lg:px-8">
      <div className="mx-auto max-w-6xl space-y-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
          <div>
            <h1 className="font-display text-2xl font-semibold tracking-tight text-[#141923] dark:text-[#EDF2FA]">
              Real-Time Master Report
            </h1>
            <p className="mt-1 text-sm text-[#525C6E] dark:text-[#94A3B8]">
              Live report built strictly from real device measurements and workspace records — never fabricated data.
            </p>
          </div>
          <div className="flex flex-wrap gap-2">
            <button
              type="button"
              onClick={() => void refreshReport()}
              disabled={loadingMetrics}
              className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3.5 text-xs font-medium text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
            >
              <RefreshCw className={`h-3.5 w-3.5 ${loadingMetrics ? "animate-spin" : ""}`} />
              <span>Refresh</span>
            </button>
            <button
              type="button"
              onClick={() => void handleSynthesize()}
              disabled={synthesizing}
              className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl bg-gradient-to-r from-[#0891B2] to-[#7C3AED] px-4 text-xs font-medium text-white disabled:opacity-50"
            >
              {synthesizing ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Sparkles className="h-3.5 w-3.5" />}
              <span>{synthesizing ? "Synthesizing..." : "Generate AI Briefing"}</span>
            </button>
            <button
              type="button"
              onClick={() => handleExport("md")}
              className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3 text-xs font-medium text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
            >
              <Download className="h-3.5 w-3.5" />
              <span>MD</span>
            </button>
            <button
              type="button"
              onClick={() => handleExport("json")}
              className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3 text-xs font-medium text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
            >
              <Download className="h-3.5 w-3.5" />
              <span>JSON</span>
            </button>
          </div>
        </div>

        {error && (
          <p className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-4 py-3 text-xs text-rose-700 dark:text-rose-300">
            {error}
          </p>
        )}

        {metrics && (
          <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
            {/* Real Device Telemetry Table */}
            <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <div className="flex items-center gap-2">
                <Activity className="h-4 w-4 text-[#0F5C6E] dark:text-[#22D3EE]" />
                <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Device &amp; Network Health (Real APIs)
                </h2>
              </div>
              <dl className="mt-4 divide-y divide-[#EDF0F4] text-xs dark:divide-[#1E2940]">
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Battery</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {metrics.battery.supported && metrics.battery.levelPercent !== null
                      ? `${metrics.battery.levelPercent}% · ${metrics.battery.charging ? "Charging" : "Discharging"}`
                      : "Unavailable in browser"}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Storage Usage / Quota</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {metrics.storage.supported
                      ? `${formatBytes(metrics.storage.usageBytes)} / ${formatBytes(metrics.storage.quotaBytes)}`
                      : "Unavailable"}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">App localStorage used</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {formatBytes(metrics.storage.localStorageBytes)}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Device Memory (approx)</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {metrics.memoryGb !== null ? `${metrics.memoryGb} GB` : "Not exposed"}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Logical CPU Threads</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {metrics.cpuCores ?? "Not exposed"}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Network</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {metrics.network.online ? "Online" : "Offline"}
                    {metrics.network.effectiveType ? ` · ${metrics.network.effectiveType.toUpperCase()}` : ""}
                    {metrics.network.downlinkMbps ? ` · ${metrics.network.downlinkMbps} Mbps` : ""}
                    {metrics.network.rttMs !== null ? ` · ${metrics.network.rttMs} ms` : ""}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Display</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {metrics.screen.width}×{metrics.screen.height} ({metrics.screen.pixelRatio}×)
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Platform / Timezone</dt>
                  <dd className="font-mono text-[#141923] dark:text-[#EDF2FA]">
                    {metrics.system.platform} · {metrics.system.timezone}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Active session time</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {formatDuration(metrics.system.sessionDurationSec)}
                  </dd>
                </div>
              </dl>
            </section>

            {/* Productivity & Schedule Breakdown */}
            <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Productivity, Tasks &amp; Automations
              </h2>
              <dl className="mt-4 divide-y divide-[#EDF0F4] text-xs dark:divide-[#1E2940]">
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Pending reminders</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {reminders.filter((r) => !r.completed).length}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Completed reminders</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {reminders.filter((r) => r.completed).length}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Active alarms</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {alarms.filter((a) => a.enabled).length} / {alarms.length}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Timetable blocks completed</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {timetable.filter((t) => t.completed).length} / {timetable.length}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Flashcards due now</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {flashcards.filter((c) => c.nextReviewAt <= Date.now()).length}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Saved memories / notes</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {memories.length} / {notes.length}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Automations enabled</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {automations.filter((a) => !a.paused).length} / {automations.length}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Connected apps configured</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {apps.length}
                  </dd>
                </div>
                <div className="flex justify-between py-2.5">
                  <dt className="text-[#525C6E] dark:text-[#94A3B8]">Activity log entries (errors)</dt>
                  <dd className="font-mono tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {actionLog.length} ({actionLog.filter((l) => l.status === "error").length})
                  </dd>
                </div>
              </dl>
            </section>
          </div>
        )}

        {/* Executive AI Briefing */}
        <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
          <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
            AI Executive Briefing
          </h2>
          {briefing ? (
            <div className="ankita-prose mt-3 text-sm">
              <ReactMarkdown remarkPlugins={[remarkGfm]}>{briefing}</ReactMarkdown>
            </div>
          ) : (
            <p className="mt-2 text-xs text-[#525C6E] dark:text-[#94A3B8]">
              Click &ldquo;Generate AI Briefing&rdquo; above to have the Reporting Agent summarize your real measured metrics and top priorities.
            </p>
          )}
        </section>

        {/* Honest Unavailable Native Metrics Disclosure */}
        {metrics && (
          <section className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
            <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
              Not Exposed by Browser Sandbox
            </h2>
            <p className="mt-1 text-xs text-[#525C6E] dark:text-[#94A3B8]">
              Rather than displaying invented numbers, the following metrics require the built-in Android APK native device bridge:
            </p>
            <ul className="mt-3 list-disc space-y-1 pl-5 text-xs text-[#525C6E] dark:text-[#94A3B8]">
              {metrics.unavailableNativeMetrics.map((item) => (
                <li key={item}>{item}</li>
              ))}
            </ul>
          </section>
        )}
      </div>
    </div>
  );
}
