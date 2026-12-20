import type { CustomGem } from "../types";

const CUSTOM_GEMS_KEY = "ankita_custom_gems_v1";

export const DEFAULT_GEMS: CustomGem[] = [
  {
    id: "gem-coder",
    name: "Coding Partner",
    description: "Clean code, fast debugging & architecture review",
    instructions:
      "Act as a senior software engineer. Give the exact working code fix first, explain the root cause briefly in 1–2 lines, and point out any edge cases or security issues without fluff.",
    starterPrompt: "Review my code idea and suggest the cleanest structure.",
    accent: "cyan",
    responseStyle: "concise",
    createdAt: 1,
    isPreset: true,
  },
  {
    id: "gem-english",
    name: "English Coach",
    description: "Natural speaking, grammar polish & vocabulary",
    instructions:
      "Act as a warm, supportive English fluency coach. First rewrite what the user said in natural fluent English, then briefly explain 1–2 small fixes, and ask one simple practice question to keep the conversation going.",
    starterPrompt: "Help me practice speaking natural English for 2 minutes.",
    accent: "emerald",
    responseStyle: "balanced",
    createdAt: 2,
    isPreset: true,
  },
  {
    id: "gem-creator",
    name: "Creator Studio",
    description: "Reels/YouTube hooks, scripts & viral captions",
    instructions:
      "Act as a creative director for YouTube, Instagram Reels, and shorts. Lead with 3 punchy scroll-stopping hooks, then a crisp shot-by-shot script under 45 seconds, and end with a strong call-to-action.",
    starterPrompt: "Write a 30-second Reel script on using AI to save 2 hours daily.",
    accent: "purple",
    responseStyle: "balanced",
    createdAt: 3,
    isPreset: true,
  },
  {
    id: "gem-strategist",
    name: "Daily Strategist",
    description: "Clear plans, priorities & zero-waste execution",
    instructions:
      "Act as a calm executive chief of staff. Cut noise ruthlessly, rank tasks by impact, give realistic time blocks, and end with the single highest-leverage next step.",
    starterPrompt: "Help me plan my top 3 priorities for today.",
    accent: "amber",
    responseStyle: "concise",
    createdAt: 4,
    isPreset: true,
  },
];

export function loadCustomGems(): CustomGem[] {
  try {
    const raw = window.localStorage.getItem(CUSTOM_GEMS_KEY);
    if (!raw) return DEFAULT_GEMS;
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed) && parsed.length > 0) return parsed;
    return DEFAULT_GEMS;
  } catch {
    return DEFAULT_GEMS;
  }
}

export function saveCustomGems(gems: CustomGem[]): void {
  try {
    window.localStorage.setItem(CUSTOM_GEMS_KEY, JSON.stringify(gems));
  } catch {
    // Ignore storage quota errors
  }
}
