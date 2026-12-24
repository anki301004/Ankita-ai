import React, { useCallback, useEffect, useState } from "react";
import {
  ArrowDown,
  ArrowUp,
  CheckCircle2,
  Edit3,
  GripVertical,
  KeyRound,
  Lock,
  Plus,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
  Trash2,
  Unlock,
  X,
  Zap,
} from "lucide-react";
import { apiFetch } from "../lib/api";

type ProviderCostClass = "free_only" | "paid" | "unverified";
type ProviderTemplateId =
  | "gemini"
  | "groq"
  | "openrouter"
  | "cloudflare"
  | "openai"
  | "anthropic"
  | "mistral"
  | "custom";

interface ProviderTemplate {
  id: ProviderTemplateId;
  name: string;
  protocol: "gemini" | "openai_compatible" | "anthropic";
  defaultEndpoint: string;
  defaultModel: string;
  suggestedModels: string[];
  costClassification: ProviderCostClass;
  needsAccountId: boolean;
  freeAllowanceNote: string;
  privacyNote: string;
}

interface PublicKeyView {
  id: string;
  label: string;
  source: "env" | "vault" | "runtime";
  maskedKey: string;
  enabled: boolean;
  editable: boolean;
  status: "ready" | "cooling_down" | "auth_error" | "disabled";
  dailyRequests: number;
  totalRequests: number;
  totalErrors: number;
  rateLimitHits: number;
  cooldownRemainingSec: number;
  lastUsedAt: string | null;
  lastErrorCode: string | null;
  lastErrorMessage: string | null;
}

interface ProviderStats {
  dayKey: string;
  monthKey: string;
  dailyRequests: number;
  monthlyRequests: number;
  dailyErrors: number;
  dailyRateLimits: number;
  dailyFailoversOut: number;
  totalRequests: number;
  totalSuccesses: number;
  totalFailures: number;
  providerRemainingRequests: number | null;
  providerLimitRequests: number | null;
  providerRemainingTokens: number | null;
  providerResetAt: string | null;
  lastLatencyMs: number | null;
  avgLatencyMs: number | null;
  lastSuccessAt: string | null;
  lastErrorAt: string | null;
  lastErrorCode: string | null;
  lastErrorMessage: string | null;
  cooldownUntilIso: string | null;
  cooldownRemainingSec: number;
  consecutiveFailures: number;
}

interface ProviderView {
  id: string;
  templateId: ProviderTemplateId;
  name: string;
  kind: "gemini" | "openai_compatible" | "anthropic";
  builtin: boolean;
  enabled: boolean;
  priority: number;
  endpoint: string;
  model: string;
  fallbackModels: string[];
  modelClassification: "free_verified" | "paid_blocked" | "unverified";
  modelVerificationReason: string;
  availableFreeModels: string[];
  classification: ProviderCostClass;
  configured: boolean;
  credentialSource: "env" | "vault" | "runtime" | "none";
  maskedKey: string;
  keyCount: number;
  activeKeyCount: number;
  keys: PublicKeyView[];
  maskedAccountId: string | null;
  needsAccountId: boolean;
  status:
    | "operational"
    | "cooling_down"
    | "auth_error"
    | "disabled"
    | "unconfigured"
    | "paid_blocked"
    | "error"
    | "unverified";
  supportsMultimodal: boolean;
  supportsTools: boolean;
  freeAllowanceNote: string;
  privacyNote: string;
  lastTestedAt: string | null;
  lastTestResult: { ok: boolean; latencyMs: number | null; message: string; at: string } | null;
  coolingModels: Array<{ model: string; remainingSec: number }>;
  stats: ProviderStats;
}

interface FailoverLog {
  id: string;
  timestamp: string;
  taskType: string;
  fromProvider: string;
  toProvider: string | null;
  model: string;
  errorKind: string;
  httpStatus: number | null;
  reason: string;
  recovered: boolean;
}

interface Snapshot {
  policy: {
    FREE_ONLY: boolean;
    PAID_API_ENABLED: boolean;
    AUTO_BILLING: boolean;
    AUTO_CREDIT_PURCHASE: boolean;
    policyUpdatedAt?: string | null;
    policyUpdatedReason?: string | null;
  };
  vaultPersistent?: boolean;
  catalog?: ProviderTemplate[];
  activeProviderId: string | null;
  activeProviderName: string | null;
  configuredCount: number;
  operationalCount: number;
  totalDailyRequests: number;
  providers: ProviderView[];
  failoverLogs: FailoverLog[];
}

interface ApiManagerViewProps {
  onNotify: (msg: string) => void;
}

function statusMeta(p: ProviderView): { label: string; dot: string; text: string } {
  switch (p.status) {
    case "operational":
      return {
        label: "Operational",
        dot: "bg-emerald-500",
        text: "text-emerald-700 dark:text-emerald-400",
      };
    case "cooling_down":
      return {
        label:
          p.stats.cooldownRemainingSec > 0
            ? `Cooldown (${p.stats.cooldownRemainingSec}s)`
            : "Cooldown",
        dot: "bg-amber-500",
        text: "text-amber-700 dark:text-amber-400",
      };
    case "auth_error":
      return {
        label: "Auth error",
        dot: "bg-rose-500",
        text: "text-rose-700 dark:text-rose-400",
      };
    case "paid_blocked":
      return {
        label: "Paid blocked",
        dot: "bg-rose-500",
        text: "text-rose-700 dark:text-rose-400",
      };
    case "disabled":
      return {
        label: "Disabled",
        dot: "bg-slate-400",
        text: "text-[#525C6E] dark:text-[#94A3B8]",
      };
    case "unverified":
      return {
        label: "Unverified model",
        dot: "bg-orange-500",
        text: "text-orange-700 dark:text-orange-400",
      };
    case "unconfigured":
    default:
      return {
        label: "Not configured",
        dot: "bg-slate-300 dark:bg-slate-600",
        text: "text-[#525C6E] dark:text-[#94A3B8]",
      };
  }
}

export function ApiManagerView({ onNotify }: ApiManagerViewProps) {
  const [snapshot, setSnapshot] = useState<Snapshot | null>(null);
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);

  // Admin Bearer token kept strictly in React memory (never localStorage)
  const [adminMode, setAdminMode] = useState<"env_configured" | "claimed" | "needs_setup">(
    "needs_setup"
  );
  const [adminToken, setAdminToken] = useState<string | null>(null);
  const [adminPassInput, setAdminPassInput] = useState("");
  const [authBusy, setAuthBusy] = useState(false);

  const [testingId, setTestingId] = useState<string | null>(null);
  const [testingKeyId, setTestingKeyId] = useState<string | null>(null);
  const [verifyingOr, setVerifyingOr] = useState(false);

  // Expanded panel state per provider
  const [keysPanelId, setKeysPanelId] = useState<string | null>(null);
  const [editPanelId, setEditPanelId] = useState<string | null>(null);

  // Multi-key inputs
  const [newKeyLabel, setNewKeyLabel] = useState("");
  const [newKeyValue, setNewKeyValue] = useState("");
  const [accountDraft, setAccountDraft] = useState("");
  const [replacingKeyId, setReplacingKeyId] = useState<string | null>(null);
  const [replaceKeyDraft, setReplaceKeyDraft] = useState("");

  // Edit provider inputs
  const [editName, setEditName] = useState("");
  const [editEndpoint, setEditEndpoint] = useState("");
  const [editModelsText, setEditModelsText] = useState("");
  const [editNote, setEditNote] = useState("");
  const [editClass, setEditClass] = useState<ProviderCostClass>("free_only");

  // Drag-and-drop state
  const [dragId, setDragId] = useState<string | null>(null);
  const [dragOverId, setDragOverId] = useState<string | null>(null);

  // + Add New API Form
  const [showAddForm, setShowAddForm] = useState(false);
  const [selectedTemplate, setSelectedTemplate] = useState<ProviderTemplateId>("groq");
  const [addName, setAddName] = useState("");
  const [addEndpoint, setAddEndpoint] = useState("");
  const [addModel, setAddModel] = useState("");
  const [addExtraModels, setAddExtraModels] = useState("");
  const [addAccountId, setAddAccountId] = useState("");
  const [addPriority, setAddPriority] = useState("");
  const [addClass, setAddClass] = useState<ProviderCostClass>("free_only");
  const [addNote, setAddNote] = useState("");
  const [addEnabled, setAddEnabled] = useState(true);
  const [addConfirmed, setAddConfirmed] = useState(false);
  const [addKeyRows, setAddKeyRows] = useState<Array<{ label: string; apiKey: string }>>([
    { label: "Key 1", apiKey: "" },
  ]);

  // Guarded Zero-Cost Policy panel
  const [showPolicyPanel, setShowPolicyPanel] = useState(false);
  const [policyPass, setPolicyPass] = useState("");
  const [policyReason, setPolicyReason] = useState("");
  const [policyConfirm, setPolicyConfirm] = useState(false);

  const loadAll = useCallback(
    async (showSpinner = false) => {
      if (showSpinner) setRefreshing(true);
      try {
        const [statusRes, authRes] = await Promise.all([
          apiFetch("/api/providers/status", { cache: "no-store" }),
          apiFetch("/api/providers/admin/state", { cache: "no-store" }),
        ]);
        if (statusRes.ok) {
          setSnapshot((await statusRes.json()) as Snapshot);
        }
        if (authRes.ok) {
          const a = (await authRes.json()) as {
            mode: "env_configured" | "claimed" | "needs_setup";
          };
          setAdminMode(a.mode);
        }
      } catch {
        onNotify("Could not load AI API Manager status.");
      } finally {
        setLoading(false);
        setRefreshing(false);
      }
    },
    [onNotify]
  );

  useEffect(() => {
    void loadAll(false);
  }, [loadAll]);

  const authHeaders = (): Record<string, string> => ({
    "Content-Type": "application/json",
    ...(adminToken ? { Authorization: `Bearer ${adminToken}` } : {}),
  });

  const requireUnlocked = (): boolean => {
    if (!adminToken) {
      onNotify("Unlock Admin controls above to modify or test providers.");
      return false;
    }
    return true;
  };

  const applyTemplate = (tplId: ProviderTemplateId) => {
    setSelectedTemplate(tplId);
    const tpl = snapshot?.catalog?.find((c) => c.id === tplId);
    if (!tpl) return;
    setAddName(tpl.id === "custom" ? "" : tpl.name);
    setAddEndpoint(tpl.defaultEndpoint === "https://" ? "" : tpl.defaultEndpoint);
    setAddModel(tpl.defaultModel);
    setAddExtraModels(tpl.suggestedModels.filter((m) => m !== tpl.defaultModel).join(", "));
    setAddClass(tpl.costClassification);
    setAddNote(tpl.freeAllowanceNote);
    setAddConfirmed(tpl.costClassification === "free_only");
    setAddAccountId("");
  };

  const handleOpenAddForm = () => {
    if (!requireUnlocked()) return;
    const next = !showAddForm;
    setShowAddForm(next);
    if (next) {
      applyTemplate("custom");
      setAddPriority(String((snapshot?.providers.length || 0) + 1));
      setAddKeyRows([{ label: "Key 1", apiKey: "" }]);
    }
  };

  const handleAuthSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    const clean = adminPassInput.trim();
    if (!clean) return;
    setAuthBusy(true);
    try {
      const endpoint =
        adminMode === "needs_setup" ? "/api/providers/admin/claim" : "/api/providers/admin/login";
      const res = await apiFetch(endpoint, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ password: clean }),
      });
      const data = (await res.json()) as { ok?: boolean; token?: string; error?: string };
      if (!res.ok || !data.token) {
        onNotify(data.error || "Authentication failed.");
        return;
      }
      setAdminToken(data.token);
      setAdminPassInput("");
      if (adminMode === "needs_setup") setAdminMode("claimed");
      onNotify(
        adminMode === "needs_setup"
          ? "Admin password created and encrypted on the server."
          : "AI API Manager unlocked."
      );
    } catch {
      onNotify("Network error unlocking API Manager.");
    } finally {
      setAuthBusy(false);
    }
  };

  const handleLogout = async () => {
    if (adminToken) {
      await apiFetch("/api/providers/admin/logout", {
        method: "POST",
        headers: { Authorization: `Bearer ${adminToken}` },
      }).catch(() => undefined);
    }
    setAdminToken(null);
    setKeysPanelId(null);
    setEditPanelId(null);
    setShowAddForm(false);
    setShowPolicyPanel(false);
    onNotify("AI API Manager locked.");
  };

  const handlePatch = async (
    id: string,
    patch: Record<string, unknown>,
    successMsg?: string
  ): Promise<boolean> => {
    if (!requireUnlocked()) return false;
    try {
      const res = await apiFetch(`/api/providers/${encodeURIComponent(id)}`, {
        method: "PATCH",
        headers: authHeaders(),
        body: JSON.stringify(patch),
      });
      const data = (await res.json()) as { error?: string; snapshot?: Snapshot };
      if (!res.ok) {
        onNotify(data.error || "Update failed.");
        return false;
      }
      if (data.snapshot) setSnapshot(data.snapshot);
      if (successMsg) onNotify(successMsg);
      return true;
    } catch {
      onNotify("Failed to update provider.");
      return false;
    }
  };

  const handleReorder = async (orderedIds: string[]) => {
    if (!requireUnlocked()) return;
    try {
      const res = await apiFetch("/api/providers/reorder", {
        method: "POST",
        headers: authHeaders(),
        body: JSON.stringify({ orderedIds }),
      });
      const data = (await res.json()) as { error?: string; snapshot?: Snapshot };
      if (!res.ok) {
        onNotify(data.error || "Reorder failed.");
        return;
      }
      if (data.snapshot) setSnapshot(data.snapshot);
      onNotify("Provider priority order updated.");
    } catch {
      onNotify("Could not reorder providers.");
    }
  };

  const handleMovePriority = async (provider: ProviderView, direction: -1 | 1) => {
    if (!snapshot) return;
    const sorted = [...snapshot.providers].sort((a, b) => a.priority - b.priority);
    const idx = sorted.findIndex((p) => p.id === provider.id);
    const targetIdx = idx + direction;
    if (idx < 0 || targetIdx < 0 || targetIdx >= sorted.length) return;
    const ids = sorted.map((p) => p.id);
    const [moved] = ids.splice(idx, 1);
    ids.splice(targetIdx, 0, moved);
    await handleReorder(ids);
  };

  const handleDropOn = async (targetId: string) => {
    setDragOverId(null);
    if (!dragId || dragId === targetId || !snapshot) {
      setDragId(null);
      return;
    }
    const sorted = [...snapshot.providers].sort((a, b) => a.priority - b.priority);
    const ids = sorted.map((p) => p.id);
    const fromIdx = ids.indexOf(dragId);
    const toIdx = ids.indexOf(targetId);
    setDragId(null);
    if (fromIdx < 0 || toIdx < 0) return;
    const [moved] = ids.splice(fromIdx, 1);
    ids.splice(toIdx, 0, moved);
    await handleReorder(ids);
  };

  const handleTest = async (id: string, keyId?: string) => {
    if (!requireUnlocked()) return;
    setTestingId(id);
    setTestingKeyId(keyId || null);
    try {
      const res = await apiFetch(`/api/providers/${encodeURIComponent(id)}/test`, {
        method: "POST",
        headers: authHeaders(),
        body: JSON.stringify(keyId ? { keyId } : {}),
      });
      const data = (await res.json()) as {
        ok?: boolean;
        message?: string;
        snapshot?: Snapshot;
      };
      if (data.snapshot) setSnapshot(data.snapshot);
      onNotify(data.message || (data.ok ? "Connected." : "Connection test failed."));
    } catch {
      onNotify("Connection test request failed.");
    } finally {
      setTestingId(null);
      setTestingKeyId(null);
    }
  };

  const handleAddKey = async (providerId: string) => {
    if (!requireUnlocked()) return;
    if (!newKeyValue.trim()) {
      onNotify("Enter an API key first.");
      return;
    }
    try {
      const res = await apiFetch(`/api/providers/${encodeURIComponent(providerId)}/keys`, {
        method: "POST",
        headers: authHeaders(),
        body: JSON.stringify({ label: newKeyLabel.trim() || undefined, apiKey: newKeyValue.trim() }),
      });
      const data = (await res.json()) as { error?: string; snapshot?: Snapshot };
      if (!res.ok) {
        onNotify(data.error || "Could not save key.");
        return;
      }
      if (data.snapshot) setSnapshot(data.snapshot);
      setNewKeyLabel("");
      setNewKeyValue("");
      onNotify("API key encrypted and stored securely on the server.");
    } catch {
      onNotify("Network error saving API key.");
    }
  };

  const handleUpdateKey = async (
    providerId: string,
    keyId: string,
    patch: { enabled?: boolean; apiKey?: string; label?: string },
    msg: string
  ) => {
    if (!requireUnlocked()) return;
    try {
      const res = await apiFetch(
        `/api/providers/${encodeURIComponent(providerId)}/keys/${encodeURIComponent(keyId)}`,
        {
          method: "PATCH",
          headers: authHeaders(),
          body: JSON.stringify(patch),
        }
      );
      const data = (await res.json()) as { error?: string; snapshot?: Snapshot };
      if (!res.ok) {
        onNotify(data.error || "Could not update key.");
        return;
      }
      if (data.snapshot) setSnapshot(data.snapshot);
      setReplacingKeyId(null);
      setReplaceKeyDraft("");
      onNotify(msg);
    } catch {
      onNotify("Network error updating key.");
    }
  };

  const handleDeleteKey = async (providerId: string, keyId: string) => {
    if (!requireUnlocked()) return;
    try {
      const res = await apiFetch(
        `/api/providers/${encodeURIComponent(providerId)}/keys/${encodeURIComponent(keyId)}`,
        {
          method: "DELETE",
          headers: authHeaders(),
        }
      );
      const data = (await res.json()) as { error?: string; snapshot?: Snapshot };
      if (!res.ok) {
        onNotify(data.error || "Could not delete key.");
        return;
      }
      if (data.snapshot) setSnapshot(data.snapshot);
      onNotify("Saved API key removed from server vault.");
    } catch {
      onNotify("Network error deleting key.");
    }
  };

  const handleAddProvider = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!requireUnlocked()) return;
    const models = addExtraModels
      .split(/[,\n]/)
      .map((s) => s.trim())
      .filter(Boolean);
    const apiKeys = addKeyRows
      .filter((r) => r.apiKey.trim())
      .map((r) => ({ label: r.label.trim() || undefined, apiKey: r.apiKey.trim() }));
    const parsedPriority = Number(addPriority);

    try {
      const res = await apiFetch("/api/providers", {
        method: "POST",
        headers: authHeaders(),
        body: JSON.stringify({
          templateId: selectedTemplate,
          name: addName,
          endpoint: addEndpoint || undefined,
          model: addModel,
          models,
          apiKeys,
          accountId: addAccountId.trim() || undefined,
          priority: Number.isFinite(parsedPriority) && parsedPriority > 0 ? parsedPriority : undefined,
          enabled: addEnabled,
          costClassification: addClass,
          freeConfirmed: addConfirmed,
          freeAllowanceNote: addNote || undefined,
        }),
      });
      const data = (await res.json()) as { error?: string; snapshot?: Snapshot };
      if (!res.ok) {
        onNotify(data.error || "Could not add provider.");
        return;
      }
      if (data.snapshot) setSnapshot(data.snapshot);
      setShowAddForm(false);
      setAddKeyRows([{ label: "Key 1", apiKey: "" }]);
      onNotify("Provider added and encrypted on the server. Click Test Connection to verify it live.");
    } catch {
      onNotify("Network error adding provider.");
    }
  };

  const openEditPanel = (p: ProviderView) => {
    if (editPanelId === p.id) {
      setEditPanelId(null);
      return;
    }
    setKeysPanelId(null);
    setEditPanelId(p.id);
    setEditName(p.name);
    setEditEndpoint(p.endpoint);
    setEditModelsText(p.availableFreeModels.join(", "));
    setEditNote(p.freeAllowanceNote);
    setEditClass(p.classification);
  };

  const handleSaveEdit = async (p: ProviderView, e: React.FormEvent) => {
    e.preventDefault();
    const models = editModelsText
      .split(/[,\n]/)
      .map((m) => m.trim())
      .filter(Boolean);
    const ok = await handlePatch(
      p.id,
      {
        name: editName.trim(),
        endpoint: editEndpoint.trim(),
        models,
        freeAllowanceNote: editNote.trim(),
        costClassification: editClass,
      },
      `${p.name} configuration updated.`
    );
    if (ok) setEditPanelId(null);
  };

  const handleDeleteCustom = async (id: string, name: string) => {
    if (!requireUnlocked()) return;
    try {
      const res = await apiFetch(`/api/providers/${encodeURIComponent(id)}`, {
        method: "DELETE",
        headers: authHeaders(),
      });
      const data = (await res.json()) as { error?: string; snapshot?: Snapshot };
      if (!res.ok) {
        onNotify(data.error || "Could not delete provider.");
        return;
      }
      if (data.snapshot) setSnapshot(data.snapshot);
      onNotify(`${name} removed.`);
    } catch {
      onNotify("Network error removing provider.");
    }
  };

  const handlePolicySubmit = async (targetFreeOnly: boolean) => {
    if (!requireUnlocked()) return;
    try {
      const res = await apiFetch("/api/providers/policy", {
        method: "POST",
        headers: authHeaders(),
        body: JSON.stringify({
          freeOnly: targetFreeOnly,
          password: policyPass,
          confirmDisableFreeOnly: !targetFreeOnly && policyConfirm,
          reason: policyReason || undefined,
        }),
      });
      const data = (await res.json()) as { error?: string; snapshot?: Snapshot };
      if (!res.ok) {
        onNotify(data.error || "Policy update denied.");
        return;
      }
      if (data.snapshot) setSnapshot(data.snapshot);
      setPolicyPass("");
      setPolicyReason("");
      setPolicyConfirm(false);
      setShowPolicyPanel(false);
      onNotify(
        targetFreeOnly
          ? "Strict FREE_ONLY mode re-enabled."
          : "Admin authorization saved: paid providers unlocked (auto-billing stays OFF)."
      );
    } catch {
      onNotify("Network error updating policy.");
    }
  };

  const handleVerifyOpenRouter = async () => {
    if (!requireUnlocked()) return;
    setVerifyingOr(true);
    try {
      const res = await apiFetch("/api/providers/openrouter/verify-models", {
        method: "POST",
        headers: authHeaders(),
      });
      const data = (await res.json()) as {
        verified?: string[];
        blockedCount?: number;
        error?: string;
        snapshot?: Snapshot;
      };
      if (data.snapshot) setSnapshot(data.snapshot);
      if (data.error) {
        onNotify(`Verification failed: ${data.error}`);
      } else {
        onNotify(
          `Verified ${data.verified?.length || 0} free models (${data.blockedCount || 0} paid models blocked).`
        );
      }
    } catch {
      onNotify("Could not verify OpenRouter free models.");
    } finally {
      setVerifyingOr(false);
    }
  };

  const handleClearLogs = async () => {
    if (!requireUnlocked()) return;
    try {
      const res = await apiFetch("/api/providers/logs/clear", {
        method: "POST",
        headers: authHeaders(),
      });
      const data = (await res.json()) as { snapshot?: Snapshot };
      if (data.snapshot) setSnapshot(data.snapshot);
      onNotify("Failover logs cleared.");
    } catch {
      onNotify("Could not clear logs.");
    }
  };

  if (loading) {
    return (
      <div className="rounded-2xl border border-[#DDE2E8] bg-white p-6 text-sm text-[#525C6E] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#94A3B8]">
        Loading AI API Manager...
      </div>
    );
  }

  const isFreeOnly = snapshot?.policy.FREE_ONLY !== false;

  return (
    <div className="space-y-5">
      {/* Zero-Cost Policy Banner */}
      <div
        className={`flex flex-col gap-3 rounded-2xl border p-4 sm:flex-row sm:items-center sm:justify-between ${
          isFreeOnly
            ? "border-emerald-200 bg-emerald-50/80 dark:border-emerald-900/60 dark:bg-emerald-950/30"
            : "border-amber-300 bg-amber-50/90 dark:border-amber-800/70 dark:bg-amber-950/30"
        }`}
      >
        <div className="flex items-start gap-3">
          {isFreeOnly ? (
            <ShieldCheck className="mt-0.5 h-5 w-5 shrink-0 text-emerald-600 dark:text-emerald-400" />
          ) : (
            <ShieldAlert className="mt-0.5 h-5 w-5 shrink-0 text-amber-600 dark:text-amber-400" />
          )}
          <div>
            <p
              className={`text-sm font-semibold ${
                isFreeOnly
                  ? "text-emerald-900 dark:text-emerald-200"
                  : "text-amber-900 dark:text-amber-200"
              }`}
            >
              {isFreeOnly
                ? "Strict Zero-Cost Mode Enabled (FREE_ONLY)"
                : "Admin Override: Paid Providers Allowed"}
            </p>
            <p
              className={`mt-0.5 text-xs ${
                isFreeOnly
                  ? "text-emerald-800/80 dark:text-emerald-300/80"
                  : "text-amber-800/85 dark:text-amber-300/85"
              }`}
            >
              {isFreeOnly
                ? "Paid providers and paid models are rejected automatically. No auto-billing or credit purchases."
                : "Auto-billing and credit purchases remain permanently OFF. Re-enable FREE_ONLY anytime below."}{" "}
              {snapshot?.vaultPersistent
                ? "Keys are encrypted server-side (AES-256-GCM)."
                : "Server memory storage active."}
            </p>
          </div>
        </div>
        <div className="flex shrink-0 flex-wrap items-center gap-2">
          {adminToken && (
            <button
              type="button"
              onClick={() => setShowPolicyPanel((v) => !v)}
              className="inline-flex min-h-[34px] items-center rounded-xl border border-current/25 bg-white/80 px-3 text-xs font-medium text-[#141923] hover:bg-white dark:bg-[#0D1117] dark:text-[#EDF2FA]"
            >
              Policy Controls
            </button>
          )}
          <button
            type="button"
            onClick={() => void loadAll(true)}
            className="inline-flex min-h-[34px] items-center gap-1.5 rounded-xl border border-emerald-300 bg-white px-3 text-xs font-medium text-emerald-800 hover:bg-emerald-50 dark:border-emerald-800 dark:bg-[#0D1117] dark:text-emerald-300"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${refreshing ? "animate-spin" : ""}`} />
            <span>Refresh</span>
          </button>
        </div>
      </div>

      {/* Explicit Admin Policy Authorization Panel */}
      {adminToken && showPolicyPanel && (
        <div className="space-y-3 rounded-2xl border border-amber-300 bg-white p-4 dark:border-amber-800/70 dark:bg-[#151B23]">
          <div className="flex items-center justify-between">
            <h3 className="text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
              Zero-Cost Policy Authorization
            </h3>
            <button
              type="button"
              onClick={() => setShowPolicyPanel(false)}
              className="rounded-lg p-1 text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8]"
            >
              <X className="h-4 w-4" />
            </button>
          </div>
          {isFreeOnly ? (
            <div className="space-y-2.5 text-xs">
              <p className="text-[#525C6E] dark:text-[#94A3B8]">
                Paid providers (OpenAI, Anthropic Claude, paid Mistral models) stay blocked while FREE_ONLY is enabled. Changing this requires re-entering your admin password. Auto-billing and credit purchases stay permanently disabled.
              </p>
              <div className="grid gap-2.5 sm:grid-cols-2">
                <input
                  type="password"
                  value={policyPass}
                  onChange={(e) => setPolicyPass(e.target.value)}
                  placeholder="Re-enter admin password"
                  className="min-h-[36px] rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
                />
                <input
                  value={policyReason}
                  onChange={(e) => setPolicyReason(e.target.value)}
                  placeholder="Reason (optional)"
                  className="min-h-[36px] rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
                />
              </div>
              <label className="flex items-center gap-2 text-[#141923] dark:text-[#E2E8F0]">
                <input
                  type="checkbox"
                  checked={policyConfirm}
                  onChange={(e) => setPolicyConfirm(e.target.checked)}
                  className="h-4 w-4 rounded"
                />
                <span>I explicitly authorize allowing manually configured paid API providers.</span>
              </label>
              <div className="flex justify-end">
                <button
                  type="button"
                  disabled={!policyConfirm || !policyPass.trim()}
                  onClick={() => void handlePolicySubmit(false)}
                  className="min-h-[34px] rounded-lg bg-amber-600 px-3.5 text-xs font-medium text-white disabled:opacity-40"
                >
                  Authorize Paid APIs
                </button>
              </div>
            </div>
          ) : (
            <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
              <p className="text-[#525C6E] dark:text-[#94A3B8]">
                Paid providers are currently permitted by admin override. Re-lock anytime to enforce zero-cost protection again.
              </p>
              <button
                type="button"
                onClick={() => void handlePolicySubmit(true)}
                className="min-h-[34px] rounded-lg bg-emerald-600 px-3.5 text-xs font-medium text-white"
              >
                Re-enable FREE_ONLY Mode
              </button>
            </div>
          )}
        </div>
      )}

      {/* KPI Summary */}
      {snapshot && (
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          <div className="rounded-xl border border-[#DDE2E8] bg-white p-3.5 dark:border-[#283140] dark:bg-[#151B23]">
            <p className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
              Active Provider
            </p>
            <p className="mt-1 truncate text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
              {snapshot.activeProviderName || "None Ready"}
            </p>
          </div>
          <div className="rounded-xl border border-[#DDE2E8] bg-white p-3.5 dark:border-[#283140] dark:bg-[#151B23]">
            <p className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
              Configured
            </p>
            <p className="mt-1 text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
              {snapshot.configuredCount} / {snapshot.providers.length}
            </p>
          </div>
          <div className="rounded-xl border border-[#DDE2E8] bg-white p-3.5 dark:border-[#283140] dark:bg-[#151B23]">
            <p className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
              Operational Now
            </p>
            <p className="mt-1 text-sm font-semibold text-emerald-600 dark:text-emerald-400">
              {snapshot.operationalCount}
            </p>
          </div>
          <div className="rounded-xl border border-[#DDE2E8] bg-white p-3.5 dark:border-[#283140] dark:bg-[#151B23]">
            <p className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
              Requests Today
            </p>
            <p className="mt-1 text-sm font-semibold tabular-nums text-[#141923] dark:text-[#EDF2FA]">
              {snapshot.totalDailyRequests}
            </p>
          </div>
        </div>
      )}

      {/* Admin Unlock Bar */}
      <div className="rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#151B23]">
        {adminToken ? (
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2 text-xs font-medium text-emerald-700 dark:text-emerald-400">
              <Unlock className="h-4 w-4" />
              <span>Admin unlocked — drag cards or use arrows to set failover priority</span>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <button
                type="button"
                onClick={handleOpenAddForm}
                className="inline-flex min-h-[36px] items-center gap-1.5 rounded-lg bg-[#0F5C6E] px-3.5 text-xs font-semibold text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
              >
                <Plus className="h-3.5 w-3.5" />
                <span>Add New API</span>
              </button>
              <button
                type="button"
                onClick={() => void handleLogout()}
                className="inline-flex min-h-[36px] items-center gap-1 rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#525C6E] hover:bg-[#EDF0F4] dark:border-[#283140] dark:text-[#94A3B8] dark:hover:bg-[#1D2530]"
              >
                <Lock className="h-3.5 w-3.5" />
                <span>Lock</span>
              </button>
            </div>
          </div>
        ) : (
          <form
            onSubmit={(e) => void handleAuthSubmit(e)}
            className="flex flex-col gap-2.5 sm:flex-row sm:items-center"
          >
            <div className="flex min-w-0 flex-1 items-center gap-2 text-xs text-[#525C6E] dark:text-[#94A3B8]">
              <Lock className="h-4 w-4 shrink-0" />
              <span>
                {adminMode === "needs_setup"
                  ? "First-run setup: create an admin password to add API providers, manage keys, reorder priority, and test connections."
                  : "Enter your admin password to add, edit, test, or reorder AI API providers."}
              </span>
            </div>
            <div className="flex items-center gap-2">
              <input
                type="password"
                value={adminPassInput}
                onChange={(e) => setAdminPassInput(e.target.value)}
                placeholder={adminMode === "needs_setup" ? "Set password (6+ chars)" : "Admin password"}
                className="min-h-[36px] w-44 rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
              />
              <button
                type="submit"
                disabled={authBusy || adminPassInput.trim().length < 4}
                className="min-h-[36px] rounded-lg bg-[#0F5C6E] px-3 text-xs font-medium text-white disabled:opacity-50 dark:bg-[#38A3B8] dark:text-[#0B1117]"
              >
                {adminMode === "needs_setup" ? "Set & Unlock" : "Unlock"}
              </button>
            </div>
          </form>
        )}
      </div>

      {/* + Add New API Configuration Form */}
      {adminToken && showAddForm && (
        <form
          onSubmit={(e) => void handleAddProvider(e)}
          className="space-y-4 rounded-2xl border border-[#0F5C6E]/35 bg-white p-4 shadow-sm dark:border-[#38A3B8]/35 dark:bg-[#151B23]"
        >
          <div className="flex items-center justify-between">
            <div>
              <h3 className="text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Add New AI API Provider
              </h3>
              <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                Select any supported provider preset or configure a custom HTTPS OpenAI-compatible API.
              </p>
            </div>
            <button
              type="button"
              onClick={() => setShowAddForm(false)}
              className="rounded-lg p-1 text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8]"
            >
              <X className="h-4 w-4" />
            </button>
          </div>

          {/* 8 Provider Presets */}
          <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
            {(snapshot?.catalog || []).map((tpl) => {
              const active = selectedTemplate === tpl.id;
              return (
                <button
                  key={tpl.id}
                  type="button"
                  onClick={() => applyTemplate(tpl.id)}
                  className={`rounded-xl border px-3 py-2 text-left text-xs transition-colors ${
                    active
                      ? "border-[#0F5C6E] bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#38A3B8] dark:bg-[#132C34] dark:text-[#38A3B8]"
                      : "border-[#DDE2E8] bg-[#F6F7F9] text-[#141923] hover:border-[#0F5C6E]/40 dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
                  }`}
                >
                  <p className="truncate font-semibold">{tpl.name}</p>
                  <p className="text-[10px] opacity-75">
                    {tpl.costClassification === "free_only"
                      ? "Free tier"
                      : tpl.costClassification === "paid"
                      ? "Paid API"
                      : "Custom HTTPS"}
                  </p>
                </button>
              );
            })}
          </div>

          <div className="grid gap-3 sm:grid-cols-2">
            <div>
              <label className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
                Provider Name
              </label>
              <input
                required
                value={addName}
                onChange={(e) => setAddName(e.target.value)}
                placeholder="e.g. Cerebras Free, Mistral, OpenAI"
                className="mt-1 min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
              />
            </div>
            <div>
              <label className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
                API Base URL (HTTPS)
              </label>
              <input
                required
                type="url"
                value={addEndpoint}
                onChange={(e) => setAddEndpoint(e.target.value)}
                placeholder="https://api.example.com/v1/chat/completions"
                className="mt-1 min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 font-mono text-[11px] text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
              />
            </div>
            <div>
              <label className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
                Primary Model Name
              </label>
              <input
                required
                value={addModel}
                onChange={(e) => setAddModel(e.target.value)}
                placeholder="e.g. llama-3.3-70b-versatile"
                className="mt-1 min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 font-mono text-[11px] text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
              />
            </div>
            <div>
              <label className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
                Additional Models (comma separated)
              </label>
              <input
                value={addExtraModels}
                onChange={(e) => setAddExtraModels(e.target.value)}
                placeholder="fallback-model-1, fallback-model-2"
                className="mt-1 min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 font-mono text-[11px] text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
              />
            </div>
            <div>
              <label className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
                Priority (1 = highest)
              </label>
              <input
                type="number"
                min={1}
                max={99}
                value={addPriority}
                onChange={(e) => setAddPriority(e.target.value)}
                className="mt-1 min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
              />
            </div>
            <div>
              <label className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
                Free / Paid Classification
              </label>
              <select
                value={addClass}
                onChange={(e) => setAddClass(e.target.value as ProviderCostClass)}
                className="mt-1 min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 text-xs text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
              >
                <option value="free_only">Free Tier Only</option>
                <option value="unverified">Unverified (needs free check)</option>
                <option value="paid">Paid API (blocked in FREE_ONLY)</option>
              </select>
            </div>
          </div>

          {selectedTemplate === "cloudflare" && (
            <div>
              <label className="text-[11px] font-medium text-[#525C6E] dark:text-[#94A3B8]">
                Cloudflare Account ID
              </label>
              <input
                type="password"
                value={addAccountId}
                onChange={(e) => setAddAccountId(e.target.value)}
                placeholder="Cloudflare Account ID (encrypted server-side)"
                className="mt-1 min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
              />
            </div>
          )}

          {/* Multiple API Keys inside Add Form */}
          <div className="space-y-2 rounded-xl border border-[#EDF0F4] bg-[#F6F7F9] p-3 dark:border-[#283140] dark:bg-[#0D1117]">
            <div className="flex items-center justify-between">
              <span className="text-xs font-medium text-[#141923] dark:text-[#EDF2FA]">
                API Keys (encrypted on server, never stored in browser)
              </span>
              <button
                type="button"
                onClick={() =>
                  setAddKeyRows((rows) => [...rows, { label: `Key ${rows.length + 1}`, apiKey: "" }])
                }
                className="inline-flex items-center gap-1 text-[11px] font-medium text-[#0F5C6E] hover:underline dark:text-[#38A3B8]"
              >
                <Plus className="h-3 w-3" /> Add Another Key
              </button>
            </div>
            {addKeyRows.map((row, i) => (
              <div key={i} className="flex flex-col gap-2 sm:flex-row">
                <input
                  value={row.label}
                  onChange={(e) =>
                    setAddKeyRows((prev) =>
                      prev.map((r, idx) => (idx === i ? { ...r, label: e.target.value } : r))
                    )
                  }
                  placeholder={`Key ${i + 1}`}
                  className="min-h-[34px] rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs sm:w-36 dark:border-[#283140] dark:bg-[#151B23] dark:text-[#EDF2FA]"
                />
                <input
                  type="password"
                  value={row.apiKey}
                  onChange={(e) =>
                    setAddKeyRows((prev) =>
                      prev.map((r, idx) => (idx === i ? { ...r, apiKey: e.target.value } : r))
                    )
                  }
                  placeholder="Paste API key (masked after save)"
                  className="min-h-[34px] flex-1 rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs dark:border-[#283140] dark:bg-[#151B23] dark:text-[#EDF2FA]"
                />
                {addKeyRows.length > 1 && (
                  <button
                    type="button"
                    onClick={() => setAddKeyRows((prev) => prev.filter((_, idx) => idx !== i))}
                    className="rounded-lg px-2 text-rose-500 hover:bg-rose-50 dark:hover:bg-rose-950/40"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                )}
              </div>
            ))}
          </div>

          <input
            value={addNote}
            onChange={(e) => setAddNote(e.target.value)}
            placeholder="Free allowance or usage note (optional)"
            className="min-h-[36px] w-full rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
          />

          <div className="flex flex-col gap-2 text-xs">
            <label className="flex items-center gap-2 text-[#141923] dark:text-[#E2E8F0]">
              <input
                type="checkbox"
                checked={addEnabled}
                onChange={(e) => setAddEnabled(e.target.checked)}
                className="h-4 w-4 rounded"
              />
              <span>Enable immediately after saving</span>
            </label>
            {isFreeOnly && addClass !== "paid" && (
              <label className="flex items-center gap-2 text-[#141923] dark:text-[#E2E8F0]">
                <input
                  type="checkbox"
                  checked={addConfirmed}
                  onChange={(e) => setAddConfirmed(e.target.checked)}
                  className="h-4 w-4 rounded"
                />
                <span>I confirm this endpoint and model offer a genuine zero-cost free tier.</span>
              </label>
            )}
            {isFreeOnly && addClass === "paid" && (
              <p className="rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-[11px] text-rose-700 dark:border-rose-900/60 dark:bg-rose-950/30 dark:text-rose-300">
                Paid providers are blocked while FREE_ONLY mode is active. Use Policy Controls above if you explicitly authorize paid APIs.
              </p>
            )}
          </div>

          <div className="flex justify-end gap-2">
            <button
              type="button"
              onClick={() => setShowAddForm(false)}
              className="min-h-[36px] rounded-lg border border-[#DDE2E8] px-3.5 text-xs dark:border-[#283140]"
            >
              Cancel
            </button>
            <button
              type="submit"
              className="min-h-[36px] rounded-lg bg-[#0F5C6E] px-4 text-xs font-semibold text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
            >
              Save Provider Securely
            </button>
          </div>
        </form>
      )}

      {/* Provider Priority List (Drag-and-Drop + Up/Down) */}
      <div className="space-y-3">
        {snapshot?.providers.map((p, idx) => {
          const meta = statusMeta(p);
          const showKeys = keysPanelId === p.id;
          const showEdit = editPanelId === p.id;
          const isDragOver = dragOverId === p.id && dragId !== p.id;

          return (
            <div
              key={p.id}
              draggable={Boolean(adminToken)}
              onDragStart={() => setDragId(p.id)}
              onDragOver={(e) => {
                if (!adminToken) return;
                e.preventDefault();
                setDragOverId(p.id);
              }}
              onDragLeave={() => {
                if (dragOverId === p.id) setDragOverId(null);
              }}
              onDrop={(e) => {
                e.preventDefault();
                void handleDropOn(p.id);
              }}
              onDragEnd={() => {
                setDragId(null);
                setDragOverId(null);
              }}
              className={`rounded-2xl border bg-white p-4 transition-colors dark:bg-[#151B23] ${
                isDragOver
                  ? "border-[#0F5C6E] ring-2 ring-[#0F5C6E]/20 dark:border-[#38A3B8] dark:ring-[#38A3B8]/25"
                  : "border-[#DDE2E8] dark:border-[#283140]"
              }`}
            >
              <div className="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
                <div className="flex min-w-0 items-start gap-2.5">
                  <div
                    className={`mt-1 shrink-0 text-[#94A3B8] ${
                      adminToken ? "cursor-grab active:cursor-grabbing" : "opacity-35"
                    }`}
                    title={adminToken ? "Drag to reorder priority" : "Unlock to reorder"}
                  >
                    <GripVertical className="h-4 w-4" />
                  </div>
                  <div className="min-w-0 space-y-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-mono text-xs font-semibold text-[#0F5C6E] dark:text-[#38A3B8]">
                        #{idx + 1}
                      </span>
                      <h3 className="font-display text-base font-semibold text-[#141923] dark:text-[#EDF2FA]">
                        {p.name}
                      </h3>
                      <span
                        className={`inline-flex items-center gap-1.5 text-xs font-medium ${meta.text}`}
                      >
                        <span className={`h-2 w-2 rounded-full ${meta.dot}`} />
                        {meta.label}
                      </span>
                      <span
                        className={`rounded-md px-1.5 py-0.5 text-[10px] font-medium ${
                          p.classification === "paid"
                            ? "bg-rose-100 text-rose-700 dark:bg-rose-950/50 dark:text-rose-300"
                            : "bg-[#EDF0F4] text-[#525C6E] dark:bg-[#0D1117] dark:text-[#94A3B8]"
                        }`}
                      >
                        {p.classification === "free_only"
                          ? "Free Only"
                          : p.classification === "paid"
                          ? "Paid API"
                          : "Unverified"}
                      </span>
                    </div>
                    <p className="text-xs text-[#525C6E] dark:text-[#94A3B8]">
                      {p.freeAllowanceNote}
                    </p>
                    <p className="truncate font-mono text-[10px] text-[#7C8798]">{p.endpoint}</p>
                  </div>
                </div>

                {/* Provider Actions */}
                <div className="flex flex-wrap items-center gap-1.5">
                  <button
                    type="button"
                    disabled={!adminToken || idx === 0}
                    onClick={() => void handleMovePriority(p, -1)}
                    aria-label={`Move ${p.name} up`}
                    className="flex h-8 w-8 items-center justify-center rounded-lg border border-[#DDE2E8] text-[#525C6E] hover:bg-[#EDF0F4] disabled:opacity-35 dark:border-[#283140] dark:text-[#94A3B8]"
                  >
                    <ArrowUp className="h-3.5 w-3.5" />
                  </button>
                  <button
                    type="button"
                    disabled={!adminToken || idx === snapshot.providers.length - 1}
                    onClick={() => void handleMovePriority(p, 1)}
                    aria-label={`Move ${p.name} down`}
                    className="flex h-8 w-8 items-center justify-center rounded-lg border border-[#DDE2E8] text-[#525C6E] hover:bg-[#EDF0F4] disabled:opacity-35 dark:border-[#283140] dark:text-[#94A3B8]"
                  >
                    <ArrowDown className="h-3.5 w-3.5" />
                  </button>
                  <button
                    type="button"
                    disabled={!adminToken}
                    onClick={() =>
                      void handlePatch(
                        p.id,
                        { enabled: !p.enabled },
                        `${p.name} ${p.enabled ? "disabled" : "enabled"}.`
                      )
                    }
                    className={`min-h-[32px] rounded-lg border px-2.5 text-xs font-medium disabled:opacity-45 ${
                      p.enabled
                        ? "border-[#0F5C6E]/40 bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#38A3B8]/40 dark:bg-[#132C34] dark:text-[#38A3B8]"
                        : "border-[#DDE2E8] bg-[#F6F7F9] text-[#525C6E] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#94A3B8]"
                    }`}
                  >
                    {p.enabled ? "Enabled" : "Disabled"}
                  </button>
                  <button
                    type="button"
                    disabled={!adminToken || testingId === p.id}
                    onClick={() => void handleTest(p.id)}
                    className="inline-flex min-h-[32px] items-center gap-1 rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] disabled:opacity-45 dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
                  >
                    <Zap className="h-3 w-3" />
                    <span>
                      {testingId === p.id && !testingKeyId ? "Testing..." : "Test Connection"}
                    </span>
                  </button>
                  <button
                    type="button"
                    disabled={!adminToken}
                    onClick={() => {
                      setEditPanelId(null);
                      setKeysPanelId(showKeys ? null : p.id);
                      setNewKeyLabel("");
                      setNewKeyValue("");
                      setAccountDraft("");
                    }}
                    className={`inline-flex min-h-[32px] items-center gap-1 rounded-lg border px-2.5 text-xs font-medium disabled:opacity-45 ${
                      showKeys
                        ? "border-[#0F5C6E] bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#38A3B8] dark:bg-[#132C34] dark:text-[#38A3B8]"
                        : "border-[#DDE2E8] bg-white text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
                    }`}
                  >
                    <KeyRound className="h-3 w-3" />
                    <span>Keys ({p.keyCount})</span>
                  </button>
                  <button
                    type="button"
                    disabled={!adminToken}
                    onClick={() => openEditPanel(p)}
                    aria-label={`Edit ${p.name}`}
                    className="flex h-8 w-8 items-center justify-center rounded-lg border border-[#DDE2E8] text-[#525C6E] hover:bg-[#EDF0F4] disabled:opacity-45 dark:border-[#283140] dark:text-[#94A3B8]"
                  >
                    <Edit3 className="h-3.5 w-3.5" />
                  </button>
                  {!p.builtin && (
                    <button
                      type="button"
                      disabled={!adminToken}
                      onClick={() => void handleDeleteCustom(p.id, p.name)}
                      aria-label={`Delete ${p.name}`}
                      className="flex h-8 w-8 items-center justify-center rounded-lg border border-rose-200 text-rose-600 hover:bg-rose-50 disabled:opacity-40 dark:border-rose-900/50 dark:text-rose-400"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  )}
                </div>
              </div>

              {/* Config & Status Grid */}
              <div className="mt-3 grid gap-2.5 border-t border-[#EDF0F4] pt-3 text-xs dark:border-[#283140] sm:grid-cols-2 lg:grid-cols-4">
                <div>
                  <span className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                    Active Model
                  </span>
                  <select
                    disabled={!adminToken}
                    value={p.model}
                    onChange={(e) =>
                      void handlePatch(p.id, { model: e.target.value }, `Switched ${p.name} model.`)
                    }
                    className="mt-1 min-h-[30px] w-full min-w-0 rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2 font-mono text-[11px] text-[#141923] disabled:opacity-70 dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
                  >
                    {p.availableFreeModels.map((m) => (
                      <option key={m} value={m}>
                        {m}
                      </option>
                    ))}
                  </select>
                </div>
                <div>
                  <span className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                    Credentials ({p.activeKeyCount} active)
                  </span>
                  <p className="mt-1.5 font-mono text-[11px] text-[#141923] dark:text-[#EDF2FA]">
                    {p.maskedKey || "Not configured"}
                  </p>
                  {p.needsAccountId && (
                    <p className="font-mono text-[10px] text-[#525C6E] dark:text-[#94A3B8]">
                      Account: {p.maskedAccountId || "Not set"}
                    </p>
                  )}
                </div>
                <div>
                  <span className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                    Usage &amp; Quota
                  </span>
                  <p className="mt-1.5 tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {p.stats.dailyRequests} today · {p.stats.monthlyRequests} month
                  </p>
                  <p className="text-[10px] text-[#525C6E] dark:text-[#94A3B8]">
                    Remaining:{" "}
                    {p.stats.providerRemainingRequests !== null
                      ? `${p.stats.providerRemainingRequests}${p.stats.providerLimitRequests ? ` / ${p.stats.providerLimitRequests}` : ""}`
                      : "Not exposed"}
                  </p>
                </div>
                <div>
                  <span className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                    Health &amp; Latency
                  </span>
                  <p className="mt-1.5 tabular-nums text-[#141923] dark:text-[#EDF2FA]">
                    {p.stats.avgLatencyMs !== null ? `${p.stats.avgLatencyMs}ms avg` : "—"}
                  </p>
                  <p className="truncate text-[10px] text-[#525C6E] dark:text-[#94A3B8]">
                    {p.stats.lastSuccessAt
                      ? `OK ${new Date(p.stats.lastSuccessAt).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}`
                      : "No successful calls yet"}
                  </p>
                </div>
              </div>

              {p.coolingModels.length > 0 && (
                <p className="mt-2 text-[11px] text-amber-700 dark:text-amber-400">
                  Models cooling down (skipped automatically):{" "}
                  {p.coolingModels.map((cm) => `${cm.model} (${cm.remainingSec}s)`).join(", ")}
                </p>
              )}

              {p.id === "openrouter" && adminToken && (
                <div className="mt-2">
                  <button
                    type="button"
                    disabled={verifyingOr}
                    onClick={() => void handleVerifyOpenRouter()}
                    className="inline-flex items-center gap-1 text-[11px] font-medium text-[#0F5C6E] hover:underline dark:text-[#38A3B8]"
                  >
                    <CheckCircle2 className="h-3.5 w-3.5" />
                    <span>
                      {verifyingOr
                        ? "Checking live pricing..."
                        : "Verify live $0 free models on OpenRouter"}
                    </span>
                  </button>
                </div>
              )}

              {p.lastTestResult && (
                <p
                  className={`mt-2 text-[11px] ${
                    p.lastTestResult.ok
                      ? "text-emerald-700 dark:text-emerald-400"
                      : "text-rose-700 dark:text-rose-400"
                  }`}
                >
                  Last test: {p.lastTestResult.message}
                </p>
              )}

              {p.stats.lastErrorMessage && (
                <p className="mt-1 truncate text-[11px] text-amber-700 dark:text-amber-400">
                  Last error ({p.stats.lastErrorCode}): {p.stats.lastErrorMessage}
                </p>
              )}

              {/* Edit Provider Panel */}
              {showEdit && adminToken && (
                <form
                  onSubmit={(e) => void handleSaveEdit(p, e)}
                  className="mt-3 space-y-2.5 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 text-xs dark:border-[#283140] dark:bg-[#0D1117]"
                >
                  <p className="font-semibold text-[#141923] dark:text-[#EDF2FA]">
                    Edit {p.name}
                  </p>
                  <div className="grid gap-2.5 sm:grid-cols-2">
                    <input
                      value={editName}
                      onChange={(e) => setEditName(e.target.value)}
                      placeholder="Provider name"
                      className="min-h-[34px] rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs dark:border-[#283140] dark:bg-[#151B23] dark:text-[#EDF2FA]"
                    />
                    <input
                      value={editEndpoint}
                      onChange={(e) => setEditEndpoint(e.target.value)}
                      placeholder="API Base URL (HTTPS)"
                      className="min-h-[34px] rounded-lg border border-[#DDE2E8] bg-white px-2.5 font-mono text-[11px] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#EDF2FA]"
                    />
                    <input
                      value={editModelsText}
                      onChange={(e) => setEditModelsText(e.target.value)}
                      placeholder="Models (comma separated)"
                      className="min-h-[34px] rounded-lg border border-[#DDE2E8] bg-white px-2.5 font-mono text-[11px] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#EDF2FA]"
                    />
                    <select
                      value={editClass}
                      onChange={(e) => setEditClass(e.target.value as ProviderCostClass)}
                      className="min-h-[34px] rounded-lg border border-[#DDE2E8] bg-white px-2 text-xs dark:border-[#283140] dark:bg-[#151B23] dark:text-[#EDF2FA]"
                    >
                      <option value="free_only">Free Tier Only</option>
                      <option value="unverified">Unverified</option>
                      <option value="paid">Paid API</option>
                    </select>
                  </div>
                  <input
                    value={editNote}
                    onChange={(e) => setEditNote(e.target.value)}
                    placeholder="Free allowance note"
                    className="min-h-[34px] w-full rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs dark:border-[#283140] dark:bg-[#151B23] dark:text-[#EDF2FA]"
                  />
                  <div className="flex justify-end gap-2">
                    <button
                      type="button"
                      onClick={() => setEditPanelId(null)}
                      className="min-h-[32px] rounded-lg border border-[#DDE2E8] px-3 dark:border-[#283140]"
                    >
                      Cancel
                    </button>
                    <button
                      type="submit"
                      className="min-h-[32px] rounded-lg bg-[#0F5C6E] px-3 font-medium text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                    >
                      Save Changes
                    </button>
                  </div>
                </form>
              )}

              {/* Multi-Key Manager Panel */}
              {showKeys && adminToken && (
                <div className="mt-3 space-y-3 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 text-xs dark:border-[#283140] dark:bg-[#0D1117]">
                  <div>
                    <p className="font-semibold text-[#141923] dark:text-[#EDF2FA]">
                      API Keys for {p.name}
                    </p>
                    <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                      Safe round-robin rotation with per-key rate-limit tracking. Full saved keys are never shown again. Multiple keys do not override provider account-level quotas or terms.
                    </p>
                  </div>

                  {p.keys.length === 0 ? (
                    <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                      No keys saved yet for {p.name}. Add one below.
                    </p>
                  ) : (
                    <div className="space-y-2">
                      {p.keys.map((k) => (
                        <div
                          key={k.id}
                          className="rounded-lg border border-[#DDE2E8] bg-white p-2.5 dark:border-[#283140] dark:bg-[#151B23]"
                        >
                          <div className="flex flex-wrap items-center justify-between gap-2">
                            <div className="min-w-0">
                              <span className="font-medium text-[#141923] dark:text-[#EDF2FA]">
                                {k.label}
                              </span>
                              <span className="ml-2 font-mono text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                                {k.maskedKey}
                              </span>
                              <span className="ml-2 text-[10px] text-[#7C8798]">
                                ({k.source} · {k.status}
                                {k.cooldownRemainingSec > 0 ? ` ${k.cooldownRemainingSec}s` : ""})
                              </span>
                              <p className="mt-0.5 text-[10px] text-[#7C8798]">
                                {k.dailyRequests} req today · {k.totalRequests} total · {k.rateLimitHits} rate-limits
                              </p>
                            </div>
                            <div className="flex items-center gap-1.5">
                              <button
                                type="button"
                                disabled={testingId === p.id}
                                onClick={() => void handleTest(p.id, k.id)}
                                className="rounded-md border border-[#DDE2E8] px-2 py-1 text-[11px] hover:bg-[#EDF0F4] dark:border-[#283140]"
                              >
                                {testingId === p.id && testingKeyId === k.id ? "..." : "Test"}
                              </button>
                              {k.editable && (
                                <>
                                  <button
                                    type="button"
                                    onClick={() =>
                                      void handleUpdateKey(
                                        p.id,
                                        k.id,
                                        { enabled: !k.enabled },
                                        `${k.label} ${k.enabled ? "disabled" : "enabled"}.`
                                      )
                                    }
                                    className="rounded-md border border-[#DDE2E8] px-2 py-1 text-[11px] dark:border-[#283140]"
                                  >
                                    {k.enabled ? "Disable" : "Enable"}
                                  </button>
                                  <button
                                    type="button"
                                    onClick={() => {
                                      setReplacingKeyId(replacingKeyId === k.id ? null : k.id);
                                      setReplaceKeyDraft("");
                                    }}
                                    className="rounded-md border border-[#DDE2E8] px-2 py-1 text-[11px] dark:border-[#283140]"
                                  >
                                    Replace
                                  </button>
                                  <button
                                    type="button"
                                    onClick={() => void handleDeleteKey(p.id, k.id)}
                                    className="rounded-md border border-rose-200 p-1 text-rose-600 dark:border-rose-900/50 dark:text-rose-400"
                                    aria-label={`Delete ${k.label}`}
                                  >
                                    <Trash2 className="h-3 w-3" />
                                  </button>
                                </>
                              )}
                            </div>
                          </div>
                          {replacingKeyId === k.id && (
                            <div className="mt-2 flex gap-2">
                              <input
                                type="password"
                                value={replaceKeyDraft}
                                onChange={(e) => setReplaceKeyDraft(e.target.value)}
                                placeholder="Enter replacement API key"
                                className="min-h-[32px] flex-1 rounded-md border border-[#DDE2E8] bg-[#F6F7F9] px-2 text-xs dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
                              />
                              <button
                                type="button"
                                onClick={() =>
                                  void handleUpdateKey(
                                    p.id,
                                    k.id,
                                    { apiKey: replaceKeyDraft.trim() },
                                    `${k.label} replaced and re-encrypted.`
                                  )
                                }
                                className="rounded-md bg-[#0F5C6E] px-2.5 text-[11px] font-medium text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                              >
                                Save
                              </button>
                            </div>
                          )}
                        </div>
                      ))}
                    </div>
                  )}

                  {/* Add new key row */}
                  <div className="flex flex-col gap-2 sm:flex-row">
                    <input
                      value={newKeyLabel}
                      onChange={(e) => setNewKeyLabel(e.target.value)}
                      placeholder={`Label (e.g. ${p.name} Key ${p.keyCount + 1})`}
                      className="min-h-[34px] rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs sm:w-44 dark:border-[#283140] dark:bg-[#151B23] dark:text-[#EDF2FA]"
                    />
                    <input
                      type="password"
                      value={newKeyValue}
                      onChange={(e) => setNewKeyValue(e.target.value)}
                      placeholder={`Paste new ${p.name} API key`}
                      className="min-h-[34px] flex-1 rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs dark:border-[#283140] dark:bg-[#151B23] dark:text-[#EDF2FA]"
                    />
                    <button
                      type="button"
                      onClick={() => void handleAddKey(p.id)}
                      className="min-h-[34px] rounded-lg bg-[#0F5C6E] px-3 text-xs font-medium text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                    >
                      Add Key
                    </button>
                  </div>

                  {p.needsAccountId && (
                    <div className="flex flex-col gap-2 sm:flex-row">
                      <input
                        type="password"
                        value={accountDraft}
                        onChange={(e) => setAccountDraft(e.target.value)}
                        placeholder="Cloudflare Account ID (replace/save)"
                        className="min-h-[34px] flex-1 rounded-lg border border-[#DDE2E8] bg-white px-2.5 text-xs dark:border-[#283140] dark:bg-[#151B23] dark:text-[#EDF2FA]"
                      />
                      <button
                        type="button"
                        onClick={() => {
                          if (!accountDraft.trim()) return;
                          void handlePatch(
                            p.id,
                            { runtimeAccountId: accountDraft.trim() },
                            "Cloudflare Account ID saved and encrypted."
                          );
                          setAccountDraft("");
                        }}
                        className="min-h-[34px] rounded-lg border border-[#DDE2E8] bg-white px-3 text-xs font-medium dark:border-[#283140] dark:bg-[#151B23]"
                      >
                        Save Account ID
                      </button>
                    </div>
                  )}
                </div>
              )}
            </div>
          );
        })}
      </div>

      {/* Failover & Error Logs */}
      <div className="rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#151B23]">
        <div className="mb-3 flex items-center justify-between gap-2">
          <div>
            <h3 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
              Automatic Failover Activity
            </h3>
            <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
              Secrets and tokens are automatically redacted from every entry.
            </p>
          </div>
          {adminToken && (snapshot?.failoverLogs.length || 0) > 0 && (
            <button
              type="button"
              onClick={() => void handleClearLogs()}
              className="rounded-lg border border-[#DDE2E8] px-2.5 py-1 text-[11px] font-medium text-[#525C6E] hover:bg-[#EDF0F4] dark:border-[#283140] dark:text-[#94A3B8]"
            >
              Clear
            </button>
          )}
        </div>
        {!snapshot || snapshot.failoverLogs.length === 0 ? (
          <p className="text-xs text-[#525C6E] dark:text-[#94A3B8]">
            No failovers recorded yet. Automatic switches appear here whenever a provider hits its limit or fails.
          </p>
        ) : (
          <div className="max-h-64 space-y-2 overflow-y-auto subtle-scroll">
            {snapshot.failoverLogs.map((log) => (
              <div
                key={log.id}
                className="rounded-xl border border-[#EDF0F4] bg-[#F6F7F9] px-3 py-2 text-xs dark:border-[#283140] dark:bg-[#0D1117]"
              >
                <div className="flex flex-wrap items-center justify-between gap-1">
                  <span className="font-medium text-[#141923] dark:text-[#EDF2FA]">
                    {log.fromProvider} → {log.toProvider || "none"} ({log.errorKind})
                    {log.recovered ? " · recovered" : ""}
                  </span>
                  <span className="font-mono text-[10px] text-[#525C6E] dark:text-[#94A3B8]">
                    {new Date(log.timestamp).toLocaleTimeString()}
                    {log.httpStatus ? ` · HTTP ${log.httpStatus}` : ""}
                  </span>
                </div>
                <p className="mt-0.5 truncate text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                  {log.reason}
                </p>
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
