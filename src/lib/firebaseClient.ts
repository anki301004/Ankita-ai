import { initializeApp, getApps, type FirebaseApp } from "firebase/app";
import {
  browserSessionPersistence,
  createUserWithEmailAndPassword,
  getAuth,
  indexedDBLocalPersistence,
  onAuthStateChanged,
  setPersistence,
  signInWithEmailAndPassword,
  signOut,
  type Auth,
  type User,
} from "firebase/auth";
import {
  ReCaptchaV3Provider,
  getToken as getAppCheckToken,
  initializeAppCheck,
  type AppCheck,
} from "firebase/app-check";
import {
  clearClientAuthSession,
  registerClientIdentityProvider,
} from "./authClient";

// ============================================================================
// ANKITA AI — REAL FIREBASE WEB AUTHENTICATION & OPTIONAL APP CHECK CLIENT
// - Uses only public VITE_FIREBASE_* identifiers supplied via environment.
// - Never embeds private service-account keys or invents project credentials.
// - Persists auth state via Firebase IndexedDB persistence (with session
//   fallback); never stores passwords or raw tokens in localStorage.
// - Never logs ID tokens, App Check tokens, or Authorization headers.
// ============================================================================

export interface FirebaseWebConfig {
  apiKey: string;
  authDomain: string;
  projectId: string;
  storageBucket?: string;
  messagingSenderId?: string;
  appId: string;
  recaptchaSiteKey?: string;
}

export interface AuthUserSummary {
  uid: string;
  email: string | null;
  emailVerified: boolean;
}

interface EnvLike {
  VITE_FIREBASE_API_KEY?: string;
  VITE_FIREBASE_AUTH_DOMAIN?: string;
  VITE_FIREBASE_PROJECT_ID?: string;
  VITE_FIREBASE_STORAGE_BUCKET?: string;
  VITE_FIREBASE_MESSAGING_SENDER_ID?: string;
  VITE_FIREBASE_APP_ID?: string;
  VITE_FIREBASE_RECAPTCHA_SITE_KEY?: string;
}

export interface NativeAppCheckStatus {
  configured: boolean;
  provider: "play_integrity" | "debug" | "none";
}

export interface NativeAppCheckPlugin {
  isConfigured?: () => Promise<Partial<NativeAppCheckStatus>>;
  getToken?: (options?: { forceRefresh?: boolean }) => Promise<{
    token?: string;
    expireTimeMillis?: number;
    provider?: string;
  }>;
}

let cachedApp: FirebaseApp | null = null;
let cachedAuth: Auth | null = null;
let cachedAppCheck: AppCheck | null = null;
let persistencePromise: Promise<void> | null = null;
let providerBridgeInitialized = false;

function readViteEnv(): EnvLike {
  const meta = import.meta as ImportMeta & { env?: EnvLike };
  return meta.env ?? {};
}

export function readFirebaseWebConfig(env: EnvLike = readViteEnv()): FirebaseWebConfig | null {
  const apiKey = env.VITE_FIREBASE_API_KEY?.trim() || "";
  const projectId = env.VITE_FIREBASE_PROJECT_ID?.trim() || "";
  const appId = env.VITE_FIREBASE_APP_ID?.trim() || "";
  if (!apiKey || !projectId || !appId) {
    return null;
  }
  const authDomain = env.VITE_FIREBASE_AUTH_DOMAIN?.trim() || `${projectId}.firebaseapp.com`;
  return {
    apiKey,
    authDomain,
    projectId,
    storageBucket: env.VITE_FIREBASE_STORAGE_BUCKET?.trim() || undefined,
    messagingSenderId: env.VITE_FIREBASE_MESSAGING_SENDER_ID?.trim() || undefined,
    appId,
    recaptchaSiteKey: env.VITE_FIREBASE_RECAPTCHA_SITE_KEY?.trim() || undefined,
  };
}

export function isFirebaseWebConfigured(env: EnvLike = readViteEnv()): boolean {
  return readFirebaseWebConfig(env) !== null;
}

export function getMissingFirebaseWebEnvKeys(env: EnvLike = readViteEnv()): string[] {
  const missing: string[] = [];
  if (!env.VITE_FIREBASE_API_KEY?.trim()) missing.push("VITE_FIREBASE_API_KEY");
  if (!env.VITE_FIREBASE_PROJECT_ID?.trim()) missing.push("VITE_FIREBASE_PROJECT_ID");
  if (!env.VITE_FIREBASE_APP_ID?.trim()) missing.push("VITE_FIREBASE_APP_ID");
  return missing;
}

export function getNativeAppCheckPlugin(): NativeAppCheckPlugin | null {
  if (typeof window === "undefined") return null;
  const cap = (window as unknown as {
    Capacitor?: { Plugins?: Record<string, NativeAppCheckPlugin | undefined> };
  }).Capacitor;
  return cap?.Plugins?.AnkitaAppCheck ?? null;
}

export async function getNativeAppCheckStatus(
  pluginOverride?: NativeAppCheckPlugin | null
): Promise<NativeAppCheckStatus> {
  const plugin = pluginOverride !== undefined ? pluginOverride : getNativeAppCheckPlugin();
  if (!plugin) return { configured: false, provider: "none" };
  if (!plugin.isConfigured) return { configured: Boolean(plugin.getToken), provider: "none" };
  try {
    const res = await plugin.isConfigured();
    const provider =
      res?.provider === "play_integrity" || res?.provider === "debug" ? res.provider : "none";
    return { configured: Boolean(res?.configured), provider };
  } catch {
    return { configured: false, provider: "none" };
  }
}

/**
 * Retrieves a real native Android App Check token from AnkitaAppCheckPlugin when
 * registered and configured. Never fabricates tokens and never logs token values.
 */
export async function getNativeAppCheckToken(
  forceRefresh = false,
  pluginOverride?: NativeAppCheckPlugin | null
): Promise<string | undefined> {
  const plugin = pluginOverride !== undefined ? pluginOverride : getNativeAppCheckPlugin();
  if (!plugin?.getToken) return undefined;
  try {
    if (plugin.isConfigured) {
      const status = await plugin.isConfigured();
      if (!status?.configured) return undefined;
    }
    const res = await plugin.getToken({ forceRefresh });
    if (typeof res?.token === "string" && res.token.trim()) {
      return res.token.trim();
    }
  } catch {
    // Never log token retrieval exceptions that could expose provider details.
    return undefined;
  }
  return undefined;
}

async function resolveOptionalAppCheckToken(forceRefresh = false): Promise<string | undefined> {
  // Prefer native Android App Check plugin (Play Integrity on release builds).
  const nativeToken = await getNativeAppCheckToken(forceRefresh);
  if (nativeToken) return nativeToken;

  if (cachedAppCheck) {
    try {
      const res = await getAppCheckToken(cachedAppCheck, forceRefresh);
      return res.token?.trim() || undefined;
    } catch {
      return undefined;
    }
  }

  return undefined;
}

export async function refreshAppCheckToken(): Promise<string | undefined> {
  return resolveOptionalAppCheckToken(true);
}

function ensureFirebaseAuthInstance(): Auth | null {
  if (cachedAuth) return cachedAuth;
  const config = readFirebaseWebConfig();
  if (!config) return null;

  const existing = getApps().find((app) => app.name === "[DEFAULT]") ?? null;
  cachedApp =
    existing ??
    initializeApp({
      apiKey: config.apiKey,
      authDomain: config.authDomain,
      projectId: config.projectId,
      storageBucket: config.storageBucket,
      messagingSenderId: config.messagingSenderId,
      appId: config.appId,
    });

  cachedAuth = getAuth(cachedApp);

  if (typeof window !== "undefined" && config.recaptchaSiteKey && !cachedAppCheck) {
    try {
      cachedAppCheck = initializeAppCheck(cachedApp, {
        provider: new ReCaptchaV3Provider(config.recaptchaSiteKey),
        isTokenAutoRefreshEnabled: true,
      });
    } catch {
      cachedAppCheck = null;
    }
  }

  if (typeof window !== "undefined" && !persistencePromise) {
    persistencePromise = setPersistence(cachedAuth, indexedDBLocalPersistence).catch(() =>
      setPersistence(cachedAuth!, browserSessionPersistence).catch(() => undefined)
    );
  }

  return cachedAuth;
}

function toUserSummary(user: User | null): AuthUserSummary | null {
  if (!user) return null;
  return {
    uid: user.uid,
    email: user.email,
    emailVerified: user.emailVerified,
  };
}

function attachIdentityBridge(auth: Auth): void {
  if (providerBridgeInitialized) return;
  providerBridgeInitialized = true;

  onAuthStateChanged(auth, (user) => {
    if (!user) {
      registerClientIdentityProvider(null);
      return;
    }
    registerClientIdentityProvider(async () => {
      const current = auth.currentUser;
      if (!current) return null;
      const firebaseIdToken = await current.getIdToken(false);
      const appCheckToken = await resolveOptionalAppCheckToken(false);
      return {
        firebaseIdToken,
        appCheckToken,
      };
    });
  });
}

export function initFirebaseWebAuth(): boolean {
  const auth = ensureFirebaseAuthInstance();
  if (!auth) return false;
  attachIdentityBridge(auth);
  return true;
}

export function subscribeToAuthState(
  callback: (user: AuthUserSummary | null) => void
): () => void {
  const auth = ensureFirebaseAuthInstance();
  if (!auth) {
    callback(null);
    return () => undefined;
  }
  attachIdentityBridge(auth);
  return onAuthStateChanged(auth, (user) => {
    callback(toUserSummary(user));
  });
}

export function mapFirebaseAuthError(err: unknown): string {
  const code = String((err as { code?: unknown } | null)?.code || "").toLowerCase();
  switch (code) {
    case "auth/invalid-email":
      return "Enter a valid email address.";
    case "auth/invalid-credential":
    case "auth/user-not-found":
    case "auth/wrong-password":
      return "Incorrect email or password.";
    case "auth/email-already-in-use":
      return "An account already exists with this email. Sign in instead.";
    case "auth/weak-password":
      return "Choose a stronger password (at least 6 characters).";
    case "auth/operation-not-allowed":
      return "Email/Password sign-in is not enabled yet in Firebase Console (Authentication → Sign-in method).";
    case "auth/too-many-requests":
      return "Too many attempts. Please wait a moment and try again.";
    case "auth/user-disabled":
      return "This account has been disabled.";
    case "auth/network-request-failed":
      return "Network error while contacting authentication service.";
    case "auth/user-token-expired":
    case "auth/invalid-user-token":
      return "Your session expired. Please sign in again.";
    default:
      return "Authentication failed. Please check your credentials and try again.";
  }
}

export async function signInWithEmail(email: string, password: string): Promise<AuthUserSummary> {
  const auth = ensureFirebaseAuthInstance();
  if (!auth) {
    throw new Error("Firebase Web configuration is missing.");
  }
  attachIdentityBridge(auth);
  if (persistencePromise) await persistencePromise;
  const cleanEmail = email.trim();
  const cred = await signInWithEmailAndPassword(auth, cleanEmail, password);
  clearClientAuthSession();
  return {
    uid: cred.user.uid,
    email: cred.user.email,
    emailVerified: cred.user.emailVerified,
  };
}

export async function createAccountWithEmail(
  email: string,
  password: string
): Promise<AuthUserSummary> {
  const auth = ensureFirebaseAuthInstance();
  if (!auth) {
    throw new Error("Firebase Web configuration is missing.");
  }
  attachIdentityBridge(auth);
  if (persistencePromise) await persistencePromise;
  const cleanEmail = email.trim();
  const cred = await createUserWithEmailAndPassword(auth, cleanEmail, password);
  clearClientAuthSession();
  return {
    uid: cred.user.uid,
    email: cred.user.email,
    emailVerified: cred.user.emailVerified,
  };
}

export async function signOutFirebaseUser(): Promise<void> {
  clearClientAuthSession();
  registerClientIdentityProvider(null);
  const auth = ensureFirebaseAuthInstance();
  if (!auth) return;
  await signOut(auth);
}

export async function refreshFirebaseIdToken(): Promise<boolean> {
  const auth = ensureFirebaseAuthInstance();
  const user = auth?.currentUser;
  if (!user) return false;
  await user.getIdToken(true);
  clearClientAuthSession();
  return true;
}
