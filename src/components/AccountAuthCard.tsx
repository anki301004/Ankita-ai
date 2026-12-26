import React, { useEffect, useState } from "react";
import { AlertCircle, CheckCircle2, Loader2, LogOut, RefreshCw, ShieldCheck, UserCheck } from "lucide-react";
import { resolveApiUrl } from "../lib/api";
import { ensureAppSessionToken, getCachedAppSessionToken } from "../lib/authClient";
import {
  createAccountWithEmail,
  getMissingFirebaseWebEnvKeys,
  isFirebaseWebConfigured,
  mapFirebaseAuthError,
  refreshFirebaseIdToken,
  signInWithEmail,
  signOutFirebaseUser,
  subscribeToAuthState,
  type AuthUserSummary,
} from "../lib/firebaseClient";

interface AccountAuthCardProps {
  onNotify?: (msg: string) => void;
}

export function AccountAuthCard({ onNotify }: AccountAuthCardProps) {
  const configured = isFirebaseWebConfigured();
  const missingKeys = getMissingFirebaseWebEnvKeys();

  const [mode, setMode] = useState<"signin" | "signup">("signin");
  const [user, setUser] = useState<AuthUserSummary | null>(null);
  const [initializing, setInitializing] = useState(configured);
  const [submitting, setSubmitting] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [sessionActive, setSessionActive] = useState(false);
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [statusMessage, setStatusMessage] = useState<string | null>(null);

  useEffect(() => {
    if (!configured) {
      setInitializing(false);
      return;
    }
    const unsubscribe = subscribeToAuthState((nextUser) => {
      setUser(nextUser);
      setInitializing(false);
      setSessionActive(Boolean(nextUser && getCachedAppSessionToken()));
    });
    return unsubscribe;
  }, [configured]);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    setStatusMessage(null);
    const cleanEmail = email.trim();
    if (!cleanEmail || !cleanEmail.includes("@")) {
      setError("Enter a valid email address.");
      return;
    }
    if (password.length < 6) {
      setError("Password must be at least 6 characters.");
      return;
    }

    setSubmitting(true);
    try {
      const signedIn =
        mode === "signin"
          ? await signInWithEmail(cleanEmail, password)
          : await createAccountWithEmail(cleanEmail, password);
      setUser(signedIn);
      setPassword("");
      const token = await ensureAppSessionToken(resolveApiUrl("/api/auth/session"));
      setSessionActive(Boolean(token));
      const msg =
        mode === "signin"
          ? "Signed in to ANKITA account."
          : "Account created and signed in.";
      setStatusMessage(
        token
          ? `${msg} Backend session active.`
          : `${msg} Backend session will activate once server Firebase verification is configured.`
      );
      onNotify?.(msg);
    } catch (err) {
      setError(mapFirebaseAuthError(err));
    } finally {
      setSubmitting(false);
    }
  };

  const handleSignOut = async () => {
    setError(null);
    setStatusMessage(null);
    setSubmitting(true);
    try {
      await signOutFirebaseUser();
      setUser(null);
      setSessionActive(false);
      setStatusMessage("Signed out safely.");
      onNotify?.("Signed out of ANKITA account.");
    } catch {
      setError("Could not complete sign-out. Please try again.");
    } finally {
      setSubmitting(false);
    }
  };

  const handleRefreshSession = async () => {
    setError(null);
    setStatusMessage(null);
    setRefreshing(true);
    try {
      const refreshed = await refreshFirebaseIdToken();
      if (!refreshed) {
        setUser(null);
        setSessionActive(false);
        setError("Session expired. Please sign in again.");
        return;
      }
      const token = await ensureAppSessionToken(resolveApiUrl("/api/auth/session"));
      setSessionActive(Boolean(token));
      setStatusMessage(
        token
          ? "Session refreshed successfully."
          : "Firebase ID token refreshed. Backend session pending server configuration."
      );
    } catch (err) {
      setError(mapFirebaseAuthError(err));
    } finally {
      setRefreshing(false);
    }
  };

  if (!configured) {
    return (
      <div className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
        <div className="flex items-start gap-3">
          <AlertCircle className="mt-0.5 h-5 w-5 shrink-0 text-amber-600 dark:text-amber-400" />
          <div className="space-y-1.5 text-sm">
            <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#EDF2FA]">
              Account Sign-In (Firebase Web)
            </h2>
            <p className="text-xs leading-relaxed text-[#525C6E] dark:text-[#94A3B8]">
              Firebase Web authentication is not yet configured in this build. The app continues to run in{" "}
              <span className="font-mono font-medium text-[#141923] dark:text-[#EDF2FA]">optional</span>{" "}
              mode until your public Firebase Web app settings are provided:
            </p>
            <p className="font-mono text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
              {missingKeys.join(", ")}
            </p>
            <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
              In Firebase Console, also ensure Email/Password is enabled under Authentication → Sign-in method.
            </p>
          </div>
        </div>
      </div>
    );
  }

  if (initializing) {
    return (
      <div className="flex items-center gap-2.5 rounded-2xl border border-[#DDE2E8] bg-white p-5 text-sm text-[#525C6E] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#94A3B8]">
        <Loader2 className="h-4 w-4 animate-spin" />
        <span>Checking account session...</span>
      </div>
    );
  }

  if (user) {
    return (
      <div className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
          <div className="flex items-start gap-3">
            <UserCheck className="mt-0.5 h-5 w-5 shrink-0 text-emerald-600 dark:text-emerald-400" />
            <div className="space-y-1">
              <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Signed In
              </h2>
              <p className="text-xs text-[#141923] dark:text-[#EDF2FA]">
                {user.email || "Authenticated user"}
              </p>
              <p className="flex items-center gap-1.5 text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                <ShieldCheck className="h-3.5 w-3.5 text-[#0F5C6E] dark:text-[#38A3B8]" />
                <span>
                  {sessionActive
                    ? "Short-lived backend session active (memory only)"
                    : "Firebase identity active; backend session pending"}
                  {!user.emailVerified ? " · Email not verified" : ""}
                </span>
              </p>
            </div>
          </div>

          <div className="flex flex-wrap gap-2">
            <button
              type="button"
              disabled={refreshing || submitting}
              onClick={() => void handleRefreshSession()}
              className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] px-3.5 text-xs font-medium text-[#141923] hover:border-[#0F5C6E] disabled:opacity-60 dark:border-[#283140] dark:text-[#EDF2FA] dark:hover:border-[#38A3B8]"
            >
              <RefreshCw className={`h-3.5 w-3.5 ${refreshing ? "animate-spin" : ""}`} />
              <span>Refresh</span>
            </button>
            <button
              type="button"
              disabled={submitting}
              onClick={() => void handleSignOut()}
              className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] px-3.5 text-xs font-medium text-[#141923] hover:border-red-500 hover:text-red-600 disabled:opacity-60 dark:border-[#283140] dark:text-[#EDF2FA] dark:hover:border-red-400 dark:hover:text-red-400"
            >
              <LogOut className="h-3.5 w-3.5" />
              <span>Sign Out</span>
            </button>
          </div>
        </div>

        {statusMessage ? (
          <p className="mt-3 flex items-center gap-1.5 text-xs text-emerald-700 dark:text-emerald-400">
            <CheckCircle2 className="h-3.5 w-3.5 shrink-0" />
            <span>{statusMessage}</span>
          </p>
        ) : null}
        {error ? (
          <p className="mt-3 flex items-center gap-1.5 text-xs text-red-600 dark:text-red-400">
            <AlertCircle className="h-3.5 w-3.5 shrink-0" />
            <span>{error}</span>
          </p>
        ) : null}
      </div>
    );
  }

  return (
    <div className="rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#EDF2FA]">
            ANKITA Account Sign-In
          </h2>
          <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#94A3B8]">
            Sign in with Firebase email and password to bind protected API and live voice sessions. Passwords are never saved locally.
          </p>
        </div>
        <div className="inline-flex shrink-0 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-1 dark:border-[#283140] dark:bg-[#0D1117]">
          <button
            type="button"
            onClick={() => {
              setMode("signin");
              setError(null);
            }}
            className={`min-h-[32px] rounded-lg px-3 text-xs font-medium transition-colors ${
              mode === "signin"
                ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                : "text-[#525C6E] dark:text-[#93A0B4]"
            }`}
          >
            Sign In
          </button>
          <button
            type="button"
            onClick={() => {
              setMode("signup");
              setError(null);
            }}
            className={`min-h-[32px] rounded-lg px-3 text-xs font-medium transition-colors ${
              mode === "signup"
                ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                : "text-[#525C6E] dark:text-[#93A0B4]"
            }`}
          >
            Create Account
          </button>
        </div>
      </div>

      <form onSubmit={(e) => void handleSubmit(e)} className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-[1fr_1fr_auto]">
        <input
          type="email"
          required
          autoComplete="email"
          value={email}
          onChange={(e) => setEmail(e.target.value)}
          placeholder="Email address"
          className="min-h-[42px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
        />
        <input
          type="password"
          required
          minLength={6}
          autoComplete={mode === "signin" ? "current-password" : "new-password"}
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          placeholder="Password (min 6 chars)"
          className="min-h-[42px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#EDF2FA]"
        />
        <button
          type="submit"
          disabled={submitting}
          className="inline-flex min-h-[42px] items-center justify-center gap-2 rounded-xl bg-[#0F5C6E] px-5 text-xs font-semibold text-white hover:opacity-95 disabled:opacity-60 dark:bg-[#38A3B8] dark:text-[#0B1117]"
        >
          {submitting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : null}
          <span>{mode === "signin" ? "Sign In" : "Create Account"}</span>
        </button>
      </form>

      {error ? (
        <p className="mt-3 flex items-center gap-1.5 text-xs text-red-600 dark:text-red-400">
          <AlertCircle className="h-3.5 w-3.5 shrink-0" />
          <span>{error}</span>
        </p>
      ) : null}
      {statusMessage ? (
        <p className="mt-3 flex items-center gap-1.5 text-xs text-emerald-700 dark:text-emerald-400">
          <CheckCircle2 className="h-3.5 w-3.5 shrink-0" />
          <span>{statusMessage}</span>
        </p>
      ) : null}
    </div>
  );
}
