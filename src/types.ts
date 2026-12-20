export type AgentId =
  | "general"
  | "team"
  | "tutor"
  | "coder"
  | "business"
  | "writer"
  | "finance"
  | "researcher"
  | "wellness";

export type StudyMode =
  | "chat"
  | "learn"
  | "quiz"
  | "plan"
  | "revise"
  | "doubt"
  | "write"
  | "career"
  | "agent";

export type NavTab =
  | "dashboard"
  | "chat"
  | "agents"
  | "vision"
  | "docs"
  | "revision"
  | "timetable"
  | "tools"
  | "report"
  | "security"
  | "settings";

export interface StudentProfile {
  name: string;
  city: string;
  examFocus: string;
  subjects: string;
  language: "auto" | "english" | "hindi" | "hinglish";
  goals: string;
  dailyHours: string;
}

export interface ActionLink {
  label: string;
  url: string;
  description: string;
  /** True for web URLs (opens in new tab); false for tel:, sms:, mailto: native handlers */
  external?: boolean;
}

export type ThinkingDepth = "auto" | "minimal" | "low" | "medium" | "high";
export type ResponseStyle = "balanced" | "concise" | "detailed" | "hinglish";

export interface ChatAttachment {
  kind: "image" | "document" | "audio";
  mimeType: string;
  data: string;
  fileName?: string;
  previewUrl?: string;
}

export interface PipelineTraceStage {
  id: string;
  label: string;
  status: "done" | "active" | "waiting" | "skipped" | "error";
  detail: string;
}

export interface ChatMessage {
  id: string;
  role: "user" | "assistant";
  content: string;
  mode?: StudyMode;
  agentId?: AgentId;
  createdAt: number;
  imagePreview?: string;
  attachmentName?: string;
  attachmentKind?: "image" | "document" | "audio";
  thinkingLevel?: string;
  isLocalCommand?: boolean;
  actionLinks?: ActionLink[];
  sources?: Array<{ url: string; title?: string }>;
  error?: boolean;
  pipeline?: PipelineTraceStage[];
}

export interface ChatThread {
  id: string;
  title: string;
  createdAt: number;
  updatedAt: number;
  agentId?: AgentId;
  messages: ChatMessage[];
}

export type MemoryCategory = "Profile" | "Preference" | "Goal" | "Fact";

export interface MemoryItem {
  id: string;
  text: string;
  category: MemoryCategory;
  createdAt: number;
}

export interface WeakTopic {
  id: string;
  topic: string;
  subject: string;
  addedAt: number;
  lastReviewedAt?: number;
  reviewCount: number;
  status: "weak" | "improving" | "mastered";
}

export interface Flashcard {
  id: string;
  front: string;
  back: string;
  subject: string;
  createdAt: number;
  intervalDays: number;
  nextReviewAt: number;
  reviewCount: number;
}

export interface TimetableBlock {
  id: string;
  time: string;
  task: string;
  type: "Learn" | "Practice" | "Revise" | "Break";
  minutes: number;
  completed: boolean;
}

export interface QuickNote {
  id: string;
  text: string;
  createdAt: number;
}

export interface QuickContact {
  id: string;
  name: string;
  alias: string;
  phone: string;
}

export interface AlarmItem {
  id: string;
  /** 24-hour HH:MM string */
  time: string;
  label: string;
  enabled: boolean;
  repeatDaily: boolean;
  /** Date string YYYY-MM-DD when it last rang, to prevent double-firing in same minute */
  lastFiredKey?: string;
}

export interface ReminderItem {
  id: string;
  title: string;
  dueAt: number;
  completed: boolean;
  notified?: boolean;
}

export interface AppConnector {
  id: string;
  name: string;
  category: "Communication" | "Google Apps" | "Study & Media" | "Custom";
  url: string;
  description: string;
  /** True for web URLs opened in new tab, false for tel:/sms:/mailto: native handlers */
  external: boolean;
  keywords: string[];
  isCustom?: boolean;
}

export type AutomationStepKind =
  | "start_timer"
  | "set_alarm"
  | "add_reminder"
  | "add_note"
  | "set_theme"
  | "set_low_data"
  | "navigate_tab"
  | "open_app"
  | "call_contact"
  | "sms_contact"
  | "webhook";

export interface AutomationStep {
  id: string;
  kind: AutomationStepKind;
  /** Primary value (minutes, HH:MM, note text, app name, contact alias, https webhook URL, etc.) */
  value: string;
  /** Optional secondary value (alarm label, SMS text, reminder time HH:MM) */
  extra?: string;
}

export interface AutomationCondition {
  field: "always" | "online" | "battery_below" | "time_after" | "time_before" | "low_data_on";
  value?: string;
}

export interface AutomationRoutine {
  id: string;
  name: string;
  description: string;
  trigger: string;
  steps: AutomationStep[];
  condition?: AutomationCondition;
  scheduleTime?: string;
  recurring?: "none" | "daily" | "weekdays";
  paused?: boolean;
  lastRunAt?: number;
  lastStatus?: "idle" | "running" | "paused" | "completed" | "cancelled" | "skipped" | "error";
  lastSummary?: string;
}

export interface FreeResource {
  id: string;
  name: string;
  category: "Books & Lectures" | "Bihar & India Exams" | "Scholarships" | "Free Tools";
  description: string;
  url: string;
  bandwidth: string;
  keywords: string[];
}

export interface ActionLogEntry {
  id: string;
  timestamp: number;
  tool: string;
  inputSummary: string;
  outputSummary: string;
  rationale: string;
  status: "ok" | "mismatch" | "error" | "blocked";
  reversible: boolean;
}

export type LearnedRuleCategory =
  | "style"
  | "workflow"
  | "knowledge"
  | "habit"
  | "safety";

export interface LearnedRule {
  id: string;
  rule: string;
  category: LearnedRuleCategory;
  reason: string;
  enabled: boolean;
  source: "self_review" | "manual";
  confidence: "high" | "medium";
  createdAt: number;
}

export type ProposalKind = "rule" | "memory" | "automation";

export interface ImprovementProposal {
  id: string;
  title: string;
  detail: string;
  kind: ProposalKind;
  createdAt: number;
  rule?: {
    rule: string;
    category: LearnedRuleCategory;
    reason: string;
    confidence: "high" | "medium";
  };
  memory?: {
    text: string;
    category: MemoryCategory;
  };
  automation?: {
    name: string;
    description: string;
    trigger: string;
    steps: AutomationStep[];
  };
}

export interface EvolutionSnapshot {
  lastReviewedAt: number;
  totalCycles: number;
  lastMessageCount: number;
  summary: string;
  score: number;
  strengths: string[];
  nextFocus: string;
}

export interface SecurityPermissions {
  microphone: boolean;
  screenCapture: boolean;
  notifications: boolean;
  webSearch: boolean;
  automations: boolean;
  webhooks: boolean;
  memoryWrite: boolean;
}

export type CustomTone =
  | "balanced"
  | "direct"
  | "friendly"
  | "teacher"
  | "formal"
  | "hinglish";

export interface CustomGem {
  id: string;
  name: string;
  description: string;
  instructions: string;
  starterPrompt: string;
  accent: "cyan" | "purple" | "emerald" | "amber" | "rose";
  responseStyle: ResponseStyle;
  createdAt: number;
  isPreset?: boolean;
}

export interface AppPreferences {
  theme: "light" | "dark";
  lowDataMode: boolean;
  autoOpenApps?: boolean;
  liveWebSearch?: boolean;
  autoSwitchAgent?: boolean;
  activeAgent?: AgentId;
  wakeWordEnabled?: boolean;
  autonomousMode?: boolean;
  autoEvolveEnabled?: boolean;
  thinkingDepth?: ThinkingDepth;
  responseStyle?: ResponseStyle;
  neuralTtsEnabled?: boolean;
  voiceName?: string;
  strictNoInterrupt?: boolean;
  privateMode?: boolean;
  sensitiveBlur?: boolean;
  requireApprovalForSensitive?: boolean;
  showPipelineTrace?: boolean;
  lockPinHash?: string;
  permissions?: SecurityPermissions;
  customInstructions?: string;
  customTone?: CustomTone;
  activeGemId?: string | null;
}

export const MODE_META: Array<{
  id: StudyMode;
  label: string;
  keyword: string;
  shortHint: string;
}> = [
  { id: "chat", label: "Chat", keyword: "", shortHint: "Ask anything concisely" },
  { id: "learn", label: "Learn", keyword: "learn", shortHint: "Simple explanation + 3 points + Indian example" },
  { id: "quiz", label: "Quiz", keyword: "quiz", shortHint: "5 active-recall questions, one at a time" },
  { id: "plan", label: "Plan", keyword: "plan", shortHint: "Realistic daily & weekly timetable" },
  { id: "revise", label: "Revise", keyword: "revise", shortHint: "One-page summary, mnemonics, flashcards" },
  { id: "doubt", label: "Doubt", keyword: "doubt", shortHint: "Step-by-step method & hints first" },
  { id: "write", label: "Write", keyword: "write", shortHint: "Essays, applications, or emails in your voice" },
  { id: "career", label: "Career", keyword: "career", shortHint: "Paths, free skills, Indian scholarships" },
  { id: "agent", label: "Agent", keyword: "agent", shortHint: "Structured perceive → plan → act → verify → remember loop" },
];
