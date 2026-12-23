import React, { useState } from "react";
import { KeyRound, Shield, ShieldCheck } from "lucide-react";
import type {
  ActionLogEntry,
  AppConnector,
  AppPreferences,
  SecurityPermissions,
} from "../types";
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
