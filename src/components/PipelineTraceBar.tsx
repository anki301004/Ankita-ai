import React, { useState } from "react";
import { CheckCircle2, ChevronDown, ChevronRight, Clock, ShieldCheck, XCircle } from "lucide-react";
import type { PipelineTraceStage } from "../types";

interface PipelineTraceBarProps {
  stages: PipelineTraceStage[];
}

export function PipelineTraceBar({ stages }: PipelineTraceBarProps) {
  const [expanded, setExpanded] = useState(false);
  if (!stages || stages.length === 0) return null;

  const doneCount = stages.filter((s) => s.status === "done").length;

  return (
    <div className="mt-2.5 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9]/70 px-3 py-2 text-[11px] dark:border-[#1E2940] dark:bg-[#05070D]/80">
      <button
        type="button"
        onClick={() => setExpanded((v) => !v)}
        className="flex w-full items-center justify-between gap-2 text-left text-[#525C6E] hover:text-[#141923] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
      >
        <span className="inline-flex items-center gap-1.5 font-medium">
          <ShieldCheck className="h-3.5 w-3.5 text-[#0F5C6E] dark:text-[#22D3EE]" />
          <span>Execution Trace</span>
          <span className="font-mono text-[10px] opacity-75">
            {doneCount}/{stages.length} verified
          </span>
        </span>
        {expanded ? (
          <ChevronDown className="h-3.5 w-3.5" />
        ) : (
          <ChevronRight className="h-3.5 w-3.5" />
        )}
      </button>

      {expanded && (
        <ol className="mt-2 space-y-1.5 border-t border-[#DDE2E8] pt-2 dark:border-[#1E2940]">
          {stages.map((st) => (
            <li key={st.id} className="flex items-start gap-2">
              {st.status === "done" ? (
                <CheckCircle2 className="mt-0.5 h-3.5 w-3.5 shrink-0 text-emerald-500" />
              ) : st.status === "error" ? (
                <XCircle className="mt-0.5 h-3.5 w-3.5 shrink-0 text-rose-500" />
              ) : (
                <Clock className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[#94A3B8]" />
              )}
              <div className="min-w-0">
                <span className="font-medium text-[#141923] dark:text-[#EDF2FA]">
                  {st.label}
                </span>
                <span className="text-[#525C6E] dark:text-[#94A3B8]">
                  {" "}— {st.detail}
                </span>
              </div>
            </li>
          ))}
        </ol>
      )}
    </div>
  );
}
