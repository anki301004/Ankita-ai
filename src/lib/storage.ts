import type {
  ActionLogEntry,
  AlarmItem,
  AppConnector,
  AppPreferences,
  AutomationRoutine,
  ChatMessage,
  ChatThread,
  EvolutionSnapshot,
  Flashcard,
  ImprovementProposal,
  LearnedRule,
  MemoryItem,
  QuickContact,
  QuickNote,
  ReminderItem,
  StudentProfile,
  TimetableBlock,
  WeakTopic,
} from "../types";
import { DEFAULT_APP_CONNECTORS, DEFAULT_AUTOMATIONS } from "./resources";
import { DEFAULT_VOICE_ID } from "./voiceCommands";

const KEYS = {
  profile: "ankita_profile_v1",
  messages: "ankita_messages_v1",
  threads: "ankita_threads_v1",
  activeThreadId: "ankita_active_thread_v1",
  memories: "ankita_memories_v1",
  weakTopics: "ankita_weak_topics_v1",
  flashcards: "ankita_flashcards_v1",
  timetable: "ankita_timetable_v1",
  notes: "ankita_notes_v1",
  contacts: "ankita_contacts_v1",
  alarms: "ankita_alarms_v1",
  reminders: "ankita_reminders_v1",
  apps: "ankita_apps_v1",
  automations: "ankita_automations_v1",
  actionLog: "ankita_action_log_v1",
  learnedRules: "ankita_learned_rules_v1",
  proposals: "ankita_proposals_v1",
  evolution: "ankita_evolution_v1",
  prefs: "ankita_prefs_v1",
} as const;

export const DEFAULT_PROFILE: StudentProfile = {
  name: "",
  city: "Gaya, Bihar, India",
  examFocus: "",
  subjects: "",
  language: "auto",
  goals: "",
  dailyHours: "4 hours",
};

export const DEFAULT_PREFS: AppPreferences = {
  theme: "dark",
  lowDataMode: false,
  autoOpenApps: true,
  liveWebSearch: true,
  autoSwitchAgent: true,
  activeAgent: "general",
  autonomousMode: true,
  autoEvolveEnabled: true,
  thinkingDepth: "auto",
  responseStyle: "balanced",
  neuralTtsEnabled: true,
  voiceName: DEFAULT_VOICE_ID,
  strictNoInterrupt: false,
  privateMode: false,
  sensitiveBlur: false,
  requireApprovalForSensitive: true,
  showPipelineTrace: true,
  permissions: {
    microphone: true,
    screenCapture: true,
    notifications: true,
    webSearch: true,
    automations: true,
    webhooks: true,
    memoryWrite: true,
  },
};

export function createGreetingMessage(name?: string): ChatMessage {
  const greetingName = name?.trim() ? ` ${name.trim()}` : "";
  return {
    id: "greeting-initial",
    role: "assistant",
    content: `Namaste${greetingName}! I'm ANKITA — your multi-agent AI workspace for coding, business, writing, money planning, research, health habits, and learning. Pick a specialist agent above (or type \`@code\`, \`@business\`, \`@team\`, etc.) and tell me what you want to do today.`,
    mode: "chat",
    agentId: "general",
    createdAt: Date.now(),
  };
}

function safeRead<T>(key: string, fallback: T): T {
  try {
    const raw = window.localStorage.getItem(key);
    if (!raw) return fallback;
    return JSON.parse(raw) as T;
  } catch {
    return fallback;
  }
}

function safeWrite<T>(key: string, value: T): void {
  try {
    window.localStorage.setItem(key, JSON.stringify(value));
  } catch {
    // Ignore storage quota errors on constrained mobile devices
  }
}

export function loadProfile(): StudentProfile {
  return { ...DEFAULT_PROFILE, ...safeRead<Partial<StudentProfile>>(KEYS.profile, {}) };
}

export function saveProfile(profile: StudentProfile): void {
  safeWrite(KEYS.profile, profile);
}

export function loadPrefs(): AppPreferences {
  return { ...DEFAULT_PREFS, ...safeRead<Partial<AppPreferences>>(KEYS.prefs, {}) };
}

export function savePrefs(prefs: AppPreferences): void {
  safeWrite(KEYS.prefs, prefs);
}

export function deriveThreadTitle(messages: ChatMessage[], fallback = "New chat"): string {
  const firstUser = messages.find((m) => m.role === "user" && m.content.trim());
  if (!firstUser) return fallback;
  const clean = firstUser.content.replace(/\s+/g, " ").trim();
  return clean.length > 48 ? `${clean.slice(0, 48)}…` : clean;
}

export function createNewThread(name?: string): ChatThread {
  const now = Date.now();
  return {
    id: `th-${now}-${Math.random().toString(36).slice(2, 7)}`,
    title: "New chat",
    createdAt: now,
    updatedAt: now,
    agentId: "general",
    messages: [createGreetingMessage(name)],
  };
}

export function loadThreads(name?: string): ChatThread[] {
  const saved = safeRead<ChatThread[]>(KEYS.threads, []);
  if (Array.isArray(saved) && saved.length > 0) {
    return saved
      .filter((t) => t && typeof t.id === "string" && Array.isArray(t.messages))
      .slice(0, 40);
  }
  // Seamless migration from legacy single-chat storage
  const legacy = safeRead<ChatMessage[]>(KEYS.messages, []);
  if (Array.isArray(legacy) && legacy.length > 0) {
    const now = Date.now();
    const migrated: ChatThread = {
      id: `th-migrated-${now}`,
      title: deriveThreadTitle(legacy, "Previous chat"),
      createdAt: legacy[0]?.createdAt || now,
      updatedAt: legacy[legacy.length - 1]?.createdAt || now,
      agentId: "general",
      messages: legacy.slice(-60),
    };
    return [migrated];
  }
  return [createNewThread(name)];
}

export function saveThreads(threads: ChatThread[]): void {
  const trimmed = threads.slice(0, 40).map((t) => ({
    ...t,
    messages: t.messages.slice(-60).map((m) =>
      m.imagePreview ? { ...m, imagePreview: undefined } : m
    ),
  }));
  safeWrite(KEYS.threads, trimmed);
}

export function loadActiveThreadId(): string {
  return safeRead<string>(KEYS.activeThreadId, "");
}

export function saveActiveThreadId(id: string): void {
  safeWrite(KEYS.activeThreadId, id);
}

export function loadMemories(): MemoryItem[] {
  const saved = safeRead<MemoryItem[]>(KEYS.memories, []);
  if (!Array.isArray(saved)) return [];
  return saved
    .filter((m) => m && typeof m.id === "string" && typeof m.text === "string" && m.text.trim())
    .slice(0, 100);
}

export function saveMemories(items: MemoryItem[]): void {
  safeWrite(KEYS.memories, items.slice(0, 100));
}

export function loadMessages(name?: string): ChatMessage[] {
  const saved = safeRead<ChatMessage[]>(KEYS.messages, []);
  if (!Array.isArray(saved) || saved.length === 0) {
    return [createGreetingMessage(name)];
  }
  return saved.slice(-60);
}

export function saveMessages(messages: ChatMessage[]): void {
  // Strip large inline image previews before storing to protect mobile localStorage quota
  const trimmed = messages.slice(-60).map((m) =>
    m.imagePreview ? { ...m, imagePreview: undefined } : m
  );
  safeWrite(KEYS.messages, trimmed);
}

export function loadWeakTopics(): WeakTopic[] {
  const saved = safeRead<WeakTopic[]>(KEYS.weakTopics, []);
  return Array.isArray(saved) ? saved : [];
}

export function saveWeakTopics(topics: WeakTopic[]): void {
  safeWrite(KEYS.weakTopics, topics);
}

export function loadFlashcards(): Flashcard[] {
  const saved = safeRead<Flashcard[]>(KEYS.flashcards, []);
  return Array.isArray(saved) ? saved : [];
}

export function saveFlashcards(cards: Flashcard[]): void {
  safeWrite(KEYS.flashcards, cards);
}

export function loadTimetable(): TimetableBlock[] {
  const saved = safeRead<TimetableBlock[]>(KEYS.timetable, []);
  return Array.isArray(saved) ? saved : [];
}

export function saveTimetable(blocks: TimetableBlock[]): void {
  safeWrite(KEYS.timetable, blocks);
}

export function loadNotes(): QuickNote[] {
  const saved = safeRead<QuickNote[]>(KEYS.notes, []);
  return Array.isArray(saved) ? saved : [];
}

export function saveNotes(notes: QuickNote[]): void {
  safeWrite(KEYS.notes, notes);
}

export function loadContacts(): QuickContact[] {
  const saved = safeRead<QuickContact[]>(KEYS.contacts, []);
  return Array.isArray(saved) ? saved : [];
}

export function saveContacts(contacts: QuickContact[]): void {
  safeWrite(KEYS.contacts, contacts);
}

export function loadAlarms(): AlarmItem[] {
  const saved = safeRead<AlarmItem[]>(KEYS.alarms, []);
  return Array.isArray(saved) ? saved : [];
}

export function saveAlarms(alarms: AlarmItem[]): void {
  safeWrite(KEYS.alarms, alarms);
}

export function loadReminders(): ReminderItem[] {
  const saved = safeRead<ReminderItem[]>(KEYS.reminders, []);
  return Array.isArray(saved) ? saved : [];
}

export function saveReminders(reminders: ReminderItem[]): void {
  safeWrite(KEYS.reminders, reminders);
}

export function loadAppConnectors(): AppConnector[] {
  const saved = safeRead<AppConnector[]>(KEYS.apps, []);
  if (!Array.isArray(saved) || saved.length === 0) {
    return DEFAULT_APP_CONNECTORS;
  }
  return saved;
}

export function saveAppConnectors(apps: AppConnector[]): void {
  safeWrite(KEYS.apps, apps);
}

export function loadAutomations(): AutomationRoutine[] {
  const saved = safeRead<AutomationRoutine[]>(KEYS.automations, []);
  if (!Array.isArray(saved) || saved.length === 0) {
    return DEFAULT_AUTOMATIONS;
  }
  return saved;
}

export function saveAutomations(routines: AutomationRoutine[]): void {
  safeWrite(KEYS.automations, routines);
}

export function loadActionLog(): ActionLogEntry[] {
  const saved = safeRead<ActionLogEntry[]>(KEYS.actionLog, []);
  return Array.isArray(saved) ? saved.slice(0, 100) : [];
}

export function saveActionLog(entries: ActionLogEntry[]): void {
  safeWrite(KEYS.actionLog, entries.slice(0, 100));
}

export function loadLearnedRules(): LearnedRule[] {
  const saved = safeRead<LearnedRule[]>(KEYS.learnedRules, []);
  if (!Array.isArray(saved)) return [];
  return saved
    .filter((r) => r && typeof r.id === "string" && typeof r.rule === "string" && r.rule.trim())
    .slice(0, 60);
}

export function saveLearnedRules(rules: LearnedRule[]): void {
  safeWrite(KEYS.learnedRules, rules.slice(0, 60));
}

export function loadProposals(): ImprovementProposal[] {
  const saved = safeRead<ImprovementProposal[]>(KEYS.proposals, []);
  if (!Array.isArray(saved)) return [];
  return saved
    .filter((p) => p && typeof p.id === "string" && typeof p.title === "string")
    .slice(0, 30);
}

export function saveProposals(items: ImprovementProposal[]): void {
  safeWrite(KEYS.proposals, items.slice(0, 30));
}

export function loadEvolutionSnapshot(): EvolutionSnapshot | null {
  const saved = safeRead<EvolutionSnapshot | null>(KEYS.evolution, null);
  if (!saved || typeof saved.lastReviewedAt !== "number") return null;
  return saved;
}

export function saveEvolutionSnapshot(snapshot: EvolutionSnapshot | null): void {
  try {
    if (!snapshot) {
      window.localStorage.removeItem(KEYS.evolution);
      return;
    }
    window.localStorage.setItem(KEYS.evolution, JSON.stringify(snapshot));
  } catch {
    // Ignore storage quota errors
  }
}
