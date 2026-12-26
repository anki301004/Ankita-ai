import React, { useCallback, useEffect, useState } from "react";
import { KeyRound, RefreshCw, Shield, ShieldCheck, Wifi, WifiOff } from "lucide-react";
import { apiFetch, getApiBaseUrl } from "../lib/api";
import { isAndroidNativeDeviceAvailable } from "../lib/nativeDevice";
import type {
  ActionLogEntry,
  AppConnector,
  AppPreferences,
  SecurityPermissions,
} from "../types";
import { AccountAuthCard } from "./AccountAuthCard";
import { ApiManagerView } from "./ApiManagerView";
import { PermissionsSection } from "./PermissionsSection";
import { SecurityPrivacyView } from "./SecurityPrivacyView";

interface SettingsViewProps {
  prefs: AppPreferences;
  actionLog: ActionLogEntry[];
  apps: AppConnector[];
  initialSection?: "apis" | "permissions" | "security";
  onUpdatePrefs: (patch: Partial<AppPreferences>) => void;
  onUpdatePermission: (key: keyof SecurityPermissions, value: boolean) => void;
  onEmergencyStop: () => void;
  onClearActionLog: () => void;
  onExportBackup: () => void;
  onNotify: (msg: string) => void;
}

interface HealthCheckState {
  state: "checking" | "online" | "missing_url" | "offline";
  targetLabel: string;
  activeProviderName: string | null;
  configuredCount: number;
  operationalCount: number;
  error: string | null;
}

export function SettingsView({
  prefs,
  actionLog,
  apps,
  initialSection = "apis",
  onUpdatePrefs,
  onUpdatePermission,
  onEmergencyStop,
  onClearActionLog,
  onExportBackup,
  onNotify,
}: SettingsViewProps) {
  const [section, setSection] = useState<"apis" | "permissions" | "security">(initialSection);
  const [health, setHealth] = useState<HealthCheckState>({
    state: "checking",
    targetLabel: getApiBaseUrl() || "Same-origin (/api)",
    activeProviderName: null,
    configuredCount: 0,
    operationalCount: 0,
    error: null,
  });

  const checkBackendHealth = useCallback(async () => {
    const baseUrl = getApiBaseUrl();
    const isNative = isAndroidNativeDeviceAvailable();
    if (isNative && !baseUrl) {
      setHealth({
        state: "missing_url",
        targetLabel: "Not configured (VITE_API_BASE_URL empty)",
        activeProviderName: null,
        configuredCount: 0,
        operationalCount: 0,
        error: "This APK build does not include an HTTPS backend URL. AI chat, research, and live voice need a deployed backend.",
      });
      return;
    }

    const targetLabel = baseUrl || "Same-origin (/api)";
    setHealth((prev) => ({ ...prev, state: "checking", targetLabel, error: null }));
    try {
      const res = await apiFetch("/api/health", { cache: "no-store" });
      if (!res.ok) {
        throw new Error(`HTTP ${res.status}`);
      }
      const data = (await res.json()) as {
        ok?: boolean;
        activeProviderName?: string | null;
        configuredCount?: number;
        operationalCount?: number;
      };
      if (!data?.ok) {
        throw new Error("Backend did not report ok");
      }
      setHealth({
        state: "online",
        targetLabel,
        activeProviderName: data.activeProviderName ?? null,
        configuredCount: typeof data.configuredCount === "number" ? data.configuredCount : 0,
        operationalCount: typeof data.operationalCount === "number" ? data.operationalCount : 0,
        error: null,
      });
    } catch (err) {
      setHealth({
        state: "offline",
        targetLabel,
        activeProviderName: null,
        configuredCount: 0,
        operationalCount: 0,
        error:
          err instanceof Error
            ? `Could not reach backend (${err.message}).`
            : "Could not reach backend.",
      });
    }
  }, []);

  useEffect(() => {
    void checkBackendHealth();
  }, [checkBackendHealth]);

  return (
    <div className="h-full overflow-y-auto bg-[#F6F7F9] px-4 py-6 subtle-scroll dark:bg-[#05070D] sm:px-6 lg:px-8">
      <div className="mx-auto max-w-5xl space-y-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
          <div>
            <h1 className="font-display text-2xl font-semibold tracking-tight text-[#141923] dark:text-[#EDF2FA]">
              Settings
            </h1>
            <p className="mt-1 text-sm text-[#525C6E] dark:text-[#94A3B8]">
              Manually manage AI API providers, encrypted keys, failover priority, app permissions, and security controls.
            </p>
          </div>
          <div className="inline-flex flex-wrap rounded-xl border border-[#DDE2E8] bg-white p-1 dark:border-[#283140] dark:bg-[#151B23]">
            <button
              type="button"
              onClick={() => setSection("apis")}
              className={`inline-flex min-h-[38px] items-center gap-1.5 rounded-lg px-3.5 text-xs font-medium transition-colors ${
                section === "apis"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              <KeyRound className="h-3.5 w-3.5" />
              <span>AI API Manager</span>
            </button>
            <button
              type="button"
              onClick={() => setSection("permissions")}
              className={`inline-flex min-h-[38px] items-center gap-1.5 rounded-lg px-3.5 text-xs font-medium transition-colors ${
                section === "permissions"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              <ShieldCheck className="h-3.5 w-3.5" />
              <span>Permissions</span>
            </button>
            <button
              type="button"
              onClick={() => setSection("security")}
              className={`inline-flex min-h-[38px] items-center gap-1.5 rounded-lg px-3.5 text-xs font-medium transition-colors ${
                section === "security"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              <Shield className="h-3.5 w-3.5" />
              <span>Security &amp; Privacy</span>
            </button>
          </div>
        </div>

        <div className="flex flex-col gap-3 rounded-2xl border border-[#DDE2E8] bg-white px-4 py-3 dark:border-[#1E2940] dark:bg-[#0B101B] sm:flex-row sm:items-center sm:justify-between">
          <div className="flex items-start gap-2.5">
            {health.state === "online" ? (
              <Wifi className="mt-0.5 h-4 w-4 shrink-0 text-emerald-600 dark:text-emerald-400" />
            ) : (
              <WifiOff className="mt-0.5 h-4 w-4 shrink-0 text-amber-600 dark:text-amber-400" />
            )}
            <div className="text-xs">
              <div className="flex flex-wrap items-center gap-2">
                <span className="font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Backend:{" "}
                  {health.state === "online"
                    ? "Connected"
                    : health.state === "checking"
                    ? "Checking..."
                    : health.state === "missing_url"
                    ? "URL not configured"
                    : "Unreachable"}
                </span>
                <span className="font-mono text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  {health.targetLabel}
                </span>
              </div>
              {health.state === "online" ? (
                <p className="mt-0.5 text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  Active provider: {health.activeProviderName || "None configured"} ·{" "}
                  {health.operationalCount}/{health.configuredCount} operational
                </p>
              ) : health.error ? (
                <p className="mt-0.5 text-[11px] text-amber-700 dark:text-amber-300">
                  {health.error}
                </p>
              ) : null}
            </div>
          </div>
          <button
            type="button"
            disabled={health.state === "checking"}
            onClick={() => void checkBackendHealth()}
            className="inline-flex min-h-[34px] shrink-0 items-center gap-1.5 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:border-[#0F5C6E] disabled:opacity-60 dark:border-[#1E2940] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE]"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${health.state === "checking" ? "animate-spin" : ""}`} />
            <span>Check</span>
          </button>
        </div>

        <AccountAuthCard onNotify={onNotify} />

        {section === "apis" ? (
          <ApiManagerView onNotify={onNotify} />
        ) : section === "permissions" ? (
          <PermissionsSection onNotify={onNotify} />
        ) : (
          <SecurityPrivacyView
            prefs={prefs}
            actionLog={actionLog}
            apps={apps}
            onUpdatePrefs={onUpdatePrefs}
            onUpdatePermission={onUpdatePermission}
            onEmergencyStop={onEmergencyStop}
            onClearActionLog={onClearActionLog}
            onExportBackup={onExportBackup}
            onNotify={onNotify}
          />
        )}
      </div>
    </div>
  );
}
