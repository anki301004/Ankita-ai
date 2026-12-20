import React, { useState } from "react";
import { ArrowRight, Brain, CheckCircle2, Layers, Shield, Sparkles, Zap } from "lucide-react";
import {
  SPECIALIZED_ASSISTANTS,
  SYSTEM_AGENTS_13,
  type SystemAgentNode,
} from "../lib/systemAgents";
import type { AgentId } from "../types";

interface AgentsConsoleViewProps {
  activeAgent: AgentId;
  onDispatch: (prompt: string, agentId: AgentId) => void;
}

const CATEGORIES: Array<"All" | SystemAgentNode["category"]> = [
  "All",
  "Core",
  "Intelligence",
  "Execution",
  "Safety",
];

export function AgentsConsoleView({
  activeAgent,
  onDispatch,
}: AgentsConsoleViewProps) {
  const [section, setSection] = useState<"system13" | "specialized">("system13");
  const [category, setCategory] = useState<"All" | SystemAgentNode["category"]>("All");

  const filtered =
    category === "All"
      ? SYSTEM_AGENTS_13
      : SYSTEM_AGENTS_13.filter((a) => a.category === category);

  const getCategoryIcon = (cat: SystemAgentNode["category"]) => {
    if (cat === "Core") return Brain;
    if (cat === "Intelligence") return Sparkles;
    if (cat === "Execution") return Zap;
    return Shield;
  };

  return (
    <div className="h-full overflow-y-auto bg-[#F6F7F9] px-4 py-6 subtle-scroll dark:bg-[#05070D] sm:px-6 lg:px-8">
      <div className="mx-auto max-w-6xl space-y-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
          <div>
            <h1 className="font-display text-2xl font-semibold tracking-tight text-[#141923] dark:text-[#EDF2FA]">
              Multi-Agent System
            </h1>
            <p className="mt-1 text-sm text-[#525C6E] dark:text-[#94A3B8]">
              13 coordinated system agents and 14 specialized assistants routed through Gemini.
            </p>
          </div>

          <div className="inline-flex rounded-xl border border-[#DDE2E8] bg-white p-1 dark:border-[#1E2940] dark:bg-[#0B101B]">
            <button
              type="button"
              onClick={() => setSection("system13")}
              className={`min-h-[38px] whitespace-nowrap rounded-lg px-3.5 text-xs font-medium transition-colors ${
                section === "system13"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
              }`}
            >
              13 System Agents
            </button>
            <button
              type="button"
              onClick={() => setSection("specialized")}
              className={`min-h-[38px] whitespace-nowrap rounded-lg px-3.5 text-xs font-medium transition-colors ${
                section === "specialized"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
              }`}
            >
              Specialized Modes (14)
            </button>
          </div>
        </div>

        {section === "system13" ? (
          <>
            <div className="flex flex-wrap items-center gap-2 border-b border-[#DDE2E8] pb-3 dark:border-[#1E2940]">
              {CATEGORIES.map((cat) => (
                <button
                  key={cat}
                  type="button"
                  onClick={() => setCategory(cat)}
                  className={`min-h-[34px] rounded-lg px-3 text-xs font-medium transition-colors whitespace-nowrap ${
                    category === cat
                      ? "bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#121A2B] dark:text-[#22D3EE]"
                      : "text-[#525C6E] hover:text-[#141923] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                  }`}
                >
                  {cat}
                </button>
              ))}
              <span className="ml-auto font-mono text-xs text-[#525C6E] dark:text-[#94A3B8]">
                Active: {activeAgent}
              </span>
            </div>

            <div className="grid grid-cols-1 gap-4 md:grid-cols-2 lg:grid-cols-3">
              {filtered.map((agent) => {
                const Icon = getCategoryIcon(agent.category);
                return (
                  <article
                    key={agent.id}
                    className="flex flex-col justify-between rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]"
                  >
                    <div>
                      <div className="flex items-start justify-between gap-2">
                        <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#121A2B] dark:text-[#22D3EE]">
                          <Icon className="h-5 w-5" />
                        </div>
                        <span className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                          {agent.category} · {agent.runtimeScope}
                        </span>
                      </div>
                      <h2 className="mt-3.5 font-display text-base font-semibold text-[#141923] dark:text-[#EDF2FA]">
                        {agent.name}
                      </h2>
                      <p className="text-xs font-medium text-[#0F5C6E] dark:text-[#C084FC]">
                        {agent.role}
                      </p>
                      <p className="mt-2 text-xs leading-relaxed text-[#525C6E] dark:text-[#94A3B8]">
                        {agent.responsibility}
                      </p>
                      <ul className="mt-3 space-y-1">
                        {agent.capabilities.map((cap) => (
                          <li
                            key={cap}
                            className="flex items-center gap-1.5 text-xs text-[#141923] dark:text-[#CBD5E1]"
                          >
                            <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-[#0F5C6E] dark:text-[#22D3EE]" />
                            <span>{cap}</span>
                          </li>
                        ))}
                      </ul>
                    </div>

                    <button
                      type="button"
                      onClick={() => onDispatch(agent.quickPrompt, agent.mapsToAgent)}
                      className="mt-4 inline-flex min-h-[38px] w-full items-center justify-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs font-medium text-[#141923] transition-colors hover:border-[#0F5C6E] hover:text-[#0F5C6E] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE] dark:hover:text-[#22D3EE]"
                    >
                      <span>Run Agent Task</span>
                      <ArrowRight className="h-3.5 w-3.5" />
                    </button>
                  </article>
                );
              })}
            </div>
          </>
        ) : (
          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
            {SPECIALIZED_ASSISTANTS.map((preset) => (
              <article
                key={preset.id}
                className="flex flex-col justify-between rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]"
              >
                <div>
                  <div className="flex items-center justify-between text-xs text-[#525C6E] dark:text-[#94A3B8]">
                    <Layers className="h-4 w-4 text-[#7C3AED] dark:text-[#C084FC]" />
                    <span>@{preset.agentId}</span>
                  </div>
                  <h2 className="mt-3 font-display text-base font-semibold text-[#141923] dark:text-[#EDF2FA]">
                    {preset.title}
                  </h2>
                  <p className="mt-1.5 text-xs leading-relaxed text-[#525C6E] dark:text-[#94A3B8]">
                    {preset.description}
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => onDispatch(preset.prompt, preset.agentId)}
                  className="mt-4 inline-flex min-h-[38px] w-full items-center justify-center gap-1.5 rounded-xl bg-[#E6F2F4] px-3 text-xs font-medium text-[#0F5C6E] hover:bg-[#D5E9ED] dark:bg-[#121A2B] dark:text-[#22D3EE] dark:hover:bg-[#1A2640]"
                >
                  <span>Open in Chat</span>
                  <ArrowRight className="h-3.5 w-3.5" />
                </button>
              </article>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
