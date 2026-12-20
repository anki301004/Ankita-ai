import type { AgentId } from "../types";

export interface SystemAgentNode {
  id: string;
  name: string;
  role: string;
  responsibility: string;
  category: "Core" | "Intelligence" | "Execution" | "Safety";
  mapsToAgent: AgentId;
  quickPrompt: string;
  capabilities: string[];
  runtimeScope: "Live in Browser" | "Gemini Backend" | "Hybrid / Native Note";
}

export const SYSTEM_AGENTS_13: SystemAgentNode[] = [
  {
    id: "master",
    name: "Master Agent",
    role: "Orchestrator",
    responsibility: "Interprets user intent, routes tasks across specialists, and synthesizes the final response.",
    category: "Core",
    mapsToAgent: "team",
    quickPrompt: "@team break down my top 3 priorities today into an executable action plan",
    capabilities: ["Intent routing", "Multi-step orchestration", "Final synthesis"],
    runtimeScope: "Gemini Backend",
  },
  {
    id: "planning",
    name: "Planning Agent",
    role: "Task Architect",
    responsibility: "Decomposes complex goals into ordered, reversible/irreversible subtasks with time estimates.",
    category: "Core",
    mapsToAgent: "team",
    quickPrompt: "agent create a step-by-step plan to organize my week and track progress",
    capabilities: ["Goal decomposition", "Dependency order", "Reversibility tagging"],
    runtimeScope: "Gemini Backend",
  },
  {
    id: "screen",
    name: "Screen Agent",
    role: "Vision & UI",
    responsibility: "Analyzes authorized screenshots or shared screens using Gemini Vision, OCR, and element detection.",
    category: "Execution",
    mapsToAgent: "general",
    quickPrompt: "Help me analyze a screenshot and identify every important button and action",
    capabilities: ["Screen capture", "OCR extraction", "UI element guidance"],
    runtimeScope: "Hybrid / Native Note",
  },
  {
    id: "device",
    name: "Device Agent",
    role: "Telemetry & Health",
    responsibility: "Reads real browser-reported battery, storage, memory, CPU, network, and display metrics.",
    category: "Execution",
    mapsToAgent: "general",
    quickPrompt: "Summarize what I should check to keep my device fast and battery healthy",
    capabilities: ["Battery API", "Storage estimate", "Network diagnostics"],
    runtimeScope: "Live in Browser",
  },
  {
    id: "voice",
    name: "Voice Agent",
    role: "Multilingual Audio",
    responsibility: "Handles live two-way voice, speech-to-text, text-to-speech, and wake-word activation.",
    category: "Execution",
    mapsToAgent: "general",
    quickPrompt: "Switch to Hinglish voice style and summarize my pending reminders",
    capabilities: ["Hindi / English / Hinglish", "Live WebSocket voice", "Wake word"],
    runtimeScope: "Live in Browser",
  },
  {
    id: "memory",
    name: "Memory Agent",
    role: "Knowledge Base",
    responsibility: "Maintains short-term context, long-term preferences, routines, and editable personal memories.",
    category: "Core",
    mapsToAgent: "general",
    quickPrompt: "Review what goals and preferences I should save to personal memory",
    capabilities: ["Long-term recall", "Editable memories", "Routine learning"],
    runtimeScope: "Live in Browser",
  },
  {
    id: "research",
    name: "Research Agent",
    role: "Web Grounding",
    responsibility: "Runs live web search, summarizes public URLs, compares options, and attaches source citations.",
    category: "Intelligence",
    mapsToAgent: "researcher",
    quickPrompt: "@research compare the best free productivity apps with pros, cons, and official links",
    capabilities: ["Google Search grounding", "URL reading", "Source citations"],
    runtimeScope: "Gemini Backend",
  },
  {
    id: "automation",
    name: "Automation Agent",
    role: "Workflow Runner",
    responsibility: "Executes low-risk workflows with IF/ELSE conditions, triggers, timers, pause, resume, and retry.",
    category: "Execution",
    mapsToAgent: "general",
    quickPrompt: "Design an IF/ELSE morning automation workflow using timers, alarms, and notes",
    capabilities: ["IF/ELSE conditions", "Scheduled triggers", "Webhook bridge"],
    runtimeScope: "Live in Browser",
  },
  {
    id: "file",
    name: "File Agent",
    role: "Document AI",
    responsibility: "Searches local uploads, detects duplicates via SHA-256, summarizes PDFs, translates, and converts.",
    category: "Intelligence",
    mapsToAgent: "writer",
    quickPrompt: "Create a clean template structure for summarizing PDF documents and action items",
    capabilities: ["Duplicate hashing", "PDF/Image OCR", "Format conversion"],
    runtimeScope: "Gemini Backend",
  },
  {
    id: "communication",
    name: "Communication Agent",
    role: "Comms & Drafts",
    responsibility: "Drafts emails, messages, notification summaries, reply suggestions, and prepares tel/sms/WhatsApp links.",
    category: "Intelligence",
    mapsToAgent: "writer",
    quickPrompt: "@writer draft 3 polite quick-reply options for a delayed meeting message",
    capabilities: ["Reply suggestions", "Email drafting", "One-tap tel/sms/WA"],
    runtimeScope: "Live in Browser",
  },
  {
    id: "verification",
    name: "Verification Agent",
    role: "Quality Check",
    responsibility: "Checks outputs against expectations, flags low confidence, and handles retry/error recovery.",
    category: "Safety",
    mapsToAgent: "researcher",
    quickPrompt: "agent verify the key risks and assumptions in my current plan before executing",
    capabilities: ["Result checking", "Confidence grading", "Error recovery"],
    runtimeScope: "Gemini Backend",
  },
  {
    id: "safety",
    name: "Safety Agent",
    role: "Policy & Approval",
    responsibility: "Validates permissions, pauses irreversible actions for user approval, and enforces emergency stop.",
    category: "Safety",
    mapsToAgent: "general",
    quickPrompt: "List which sensitive actions should always ask for approval before running",
    capabilities: ["Permission checks", "Approval gates", "Emergency stop"],
    runtimeScope: "Live in Browser",
  },
  {
    id: "reporting",
    name: "Reporting Agent",
    role: "Master Reports",
    responsibility: "Aggregates real device metrics, active tasks, reminders, routines, and logs into one executive brief.",
    category: "Core",
    mapsToAgent: "general",
    quickPrompt: "Generate a concise productivity checklist from my daily habits and reminders",
    capabilities: ["Real metrics digest", "Export MD / JSON", "Zero fake data"],
    runtimeScope: "Gemini Backend",
  },
];

export interface SpecializedAssistantPreset {
  id: string;
  title: string;
  description: string;
  agentId: AgentId;
  prompt: string;
}

export const SPECIALIZED_ASSISTANTS: SpecializedAssistantPreset[] = [
  { id: "edu", title: "Education", description: "Concept explanations, quizzes, and revision plans", agentId: "tutor", prompt: "@tutor explain a tough concept simply with 3 key points and a quiz question" },
  { id: "code", title: "Coding", description: "Debugging, architecture, scripts, SQL, and formulas", agentId: "coder", prompt: "@code help me write and debug clean production-ready code" },
  { id: "prod", title: "Productivity", description: "Daily prioritization, checklists, and deep-work blocks", agentId: "general", prompt: "agent help me plan a focused 3-hour deep work block with clear milestones" },
  { id: "biz", title: "Business", description: "Strategy, pricing, local shops, and growth ideas", agentId: "business", prompt: "@business give me a practical 30-day growth plan for a small service business" },
  { id: "fin", title: "Finance", description: "Budgets, savings targets, ledgers, and comparisons", agentId: "finance", prompt: "@money build a balanced monthly budget and emergency fund tracker table" },
  { id: "shop", title: "Shopping", description: "Spec comparisons, value checks, and price research", agentId: "researcher", prompt: "@research help me compare two gadgets side by side before buying" },
  { id: "travel", title: "Travel", description: "Itineraries, routes, budgets, and packing lists", agentId: "team", prompt: "@team plan a practical 3-day budget trip itinerary with transport and costs" },
  { id: "health", title: "Health", description: "Daily routines, meals, sleep, and fitness habits", agentId: "wellness", prompt: "@health suggest a realistic daily energy, sleep, and hydration routine" },
  { id: "gaming", title: "Gaming", description: "FPS tuning, settings guides, builds, and tactics", agentId: "general", prompt: "Help me optimize device performance and reduce lag for smoother gaming" },
  { id: "ent", title: "Entertainment", description: "Movie/show picks, music moods, and trivia games", agentId: "general", prompt: "Recommend 5 great sci-fi movies or series with short spoiler-free summaries" },
  { id: "creative", title: "Creative Content", description: "Hooks, scripts, stories, posts, and copywriting", agentId: "writer", prompt: "@writer craft 5 engaging short-video script hooks and captions" },
  { id: "image", title: "Image Generation", description: "Detailed prompt engineering & free image studios", agentId: "writer", prompt: "Write a photorealistic image generation prompt with lighting, lens, and mood" },
  { id: "camera", title: "Camera Intelligence", description: "Photo Q&A, OCR, notes scan, and object analysis", agentId: "general", prompt: "Explain how to scan notes or solve math problems cleanly with Camera & Vision Lab" },
  { id: "smarthome", title: "Smart Home", description: "Webhook triggers, routines, and MacroDroid setup", agentId: "general", prompt: "Help me design a smart home evening routine using safe webhook triggers" },
];

export interface PipelineStageResult {
  id: string;
  label: string;
  status: "done" | "active" | "waiting" | "skipped" | "error";
  detail: string;
}

export interface ExecutionPipelineTrace {
  command: string;
  startedAt: number;
  completedAt?: number;
  stages: PipelineStageResult[];
}

export interface ManagedPlugin {
  id: string;
  name: string;
  kind: "Built-in" | "Custom Skill" | "MCP Server" | "Webhook API";
  description: string;
  endpoint?: string;
  enabled: boolean;
}

export const DEFAULT_PLUGINS: ManagedPlugin[] = [
  {
    id: "plg-gemini",
    name: "Gemini Core & Grounding",
    kind: "Built-in",
    description: "Server-side Gemini reasoning, Google Search grounding, URL context, and Vision OCR.",
    enabled: true,
  },
  {
    id: "plg-live-voice",
    name: "Gemini Live Voice",
    kind: "Built-in",
    description: "Full-duplex WebSocket voice with Hindi, English, Hinglish, live translate, and transcribe.",
    enabled: true,
  },
  {
    id: "plg-open-apis",
    name: "Free Open Knowledge APIs",
    kind: "Built-in",
    description: "Zero-quota Dictionary, Wikipedia (EN/HI), and Open-Meteo Weather.",
    enabled: true,
  },
  {
    id: "plg-macrodroid",
    name: "MacroDroid / IFTTT Webhook Bridge",
    kind: "Webhook API",
    description: "Authorized HTTPS webhook trigger for user-configured Android device automations.",
    enabled: true,
  },
  {
    id: "plg-mcp-local",
    name: "MCP Tool Registry (Local Schema)",
    kind: "MCP Server",
    description: "Extensible custom tool manifest slot for connecting your own authorized MCP servers.",
    enabled: false,
  },
];
