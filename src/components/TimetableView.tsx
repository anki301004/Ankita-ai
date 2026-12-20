import React, { useState } from "react";
import { Check, Download, Plus, Sparkles, Trash2 } from "lucide-react";
import type { TimetableBlock } from "../types";

interface TimetableViewProps {
  blocks: TimetableBlock[];
  dailyHours: string;
  onToggleBlock: (id: string) => void;
  onAddBlock: (block: Omit<TimetableBlock, "id" | "completed">) => void;
  onDeleteBlock: (id: string) => void;
  onResetChecks: () => void;
  onAskAnkitaForPlan: () => void;
}

export function TimetableView({
  blocks,
  dailyHours,
  onToggleBlock,
  onAddBlock,
  onDeleteBlock,
  onResetChecks,
  onAskAnkitaForPlan,
}: TimetableViewProps) {
  const [time, setTime] = useState("");
  const [task, setTask] = useState("");
  const [type, setType] = useState<TimetableBlock["type"]>("Learn");
  const [minutes, setMinutes] = useState("60");
  const [showAdd, setShowAdd] = useState(false);

  const totalMinutes = blocks.reduce((acc, b) => acc + (b.minutes || 0), 0);
  const completedCount = blocks.filter((b) => b.completed).length;
  const completedMinutes = blocks
    .filter((b) => b.completed)
    .reduce((acc, b) => acc + (b.minutes || 0), 0);

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!time.trim() || !task.trim()) return;
    const minsNum = Math.max(5, Math.min(360, Number(minutes) || 45));
    onAddBlock({
      time: time.trim(),
      task: task.trim(),
      type,
      minutes: minsNum,
    });
    setTime("");
    setTask("");
    setMinutes("60");
    setShowAdd(false);
  };

  const handleExport = () => {
    const lines = [
      "ANKITA — Daily Study Timetable",
      `Target daily hours: ${dailyHours || "Flexible"}`,
      "",
      ...blocks.map(
        (b) =>
          `${b.completed ? "[x]" : "[ ]"} ${b.time} | ${b.task} (${b.type}, ${b.minutes}m)`
      ),
    ];
    const blob = new Blob([lines.join("\n")], { type: "text/plain;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = "ankita-timetable.txt";
    a.click();
    URL.revokeObjectURL(url);
  };

  return (
    <div className="h-full overflow-y-auto bg-[#F6F7F9] px-4 py-6 subtle-scroll dark:bg-[#0D1117] sm:px-6">
      <div className="mx-auto max-w-4xl space-y-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
          <div>
            <h1 className="font-display text-2xl font-semibold tracking-tight text-[#141923] dark:text-[#E8EEF5]">
              Daily Study Timetable
            </h1>
            <p className="mt-1 text-sm text-[#525C6E] dark:text-[#93A0B4]">
              Planned <span className="tabular-nums">{(totalMinutes / 60).toFixed(1)}</span> hrs
              <span aria-hidden="true"> · </span>
              Completed <span className="tabular-nums">{completedCount}/{blocks.length}</span> blocks
              <span aria-hidden="true"> · </span>
              <span className="tabular-nums">{completedMinutes}</span> mins done
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={onAskAnkitaForPlan}
              className="inline-flex min-h-[42px] items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-4 text-sm font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
            >
              <Sparkles className="h-4 w-4" />
              <span>Generate with Ankita</span>
            </button>
            <button
              type="button"
              onClick={() => setShowAdd((v) => !v)}
              className="inline-flex min-h-[42px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3.5 text-sm font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
            >
              <Plus className="h-4 w-4" />
              <span>Add Block</span>
            </button>
          </div>
        </div>

        {showAdd && (
          <form
            onSubmit={handleSubmit}
            className="grid grid-cols-1 gap-3 rounded-2xl border border-[#DDE2E8] bg-white p-4 sm:grid-cols-4 dark:border-[#283140] dark:bg-[#151B23]"
          >
            <input
              type="text"
              required
              value={time}
              onChange={(e) => setTime(e.target.value)}
              placeholder="06:00 - 07:00"
              className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
            />
            <input
              type="text"
              required
              value={task}
              onChange={(e) => setTask(e.target.value)}
              placeholder="Subject / Task"
              className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none sm:col-span-2 dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
            />
            <div className="flex gap-2">
              <select
                value={type}
                onChange={(e) => setType(e.target.value as TimetableBlock["type"])}
                className="min-h-[44px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              >
                <option value="Learn">Learn</option>
                <option value="Practice">Practice</option>
                <option value="Revise">Revise</option>
                <option value="Break">Break</option>
              </select>
              <input
                type="number"
                min={5}
                max={360}
                value={minutes}
                onChange={(e) => setMinutes(e.target.value)}
                aria-label="Duration in minutes"
                className="min-h-[44px] w-16 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-2 text-center text-sm tabular-nums text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
            </div>
            <div className="flex justify-end gap-2 sm:col-span-4">
              <button
                type="button"
                onClick={() => setShowAdd(false)}
                className="min-h-[40px] rounded-xl px-4 text-sm font-medium text-[#525C6E] dark:text-[#93A0B4]"
              >
                Cancel
              </button>
              <button
                type="submit"
                className="min-h-[40px] rounded-xl bg-[#0F5C6E] px-5 text-sm font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
              >
                Save Block
              </button>
            </div>
          </form>
        )}

        {blocks.length === 0 ? (
          <div className="rounded-2xl border border-[#DDE2E8] bg-white p-6 dark:border-[#283140] dark:bg-[#151B23]">
            <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
              Your timetable is empty
            </h2>
            <p className="mt-1.5 text-sm text-[#525C6E] dark:text-[#93A0B4]">
              Tap &ldquo;Generate with Ankita&rdquo; to build a realistic daily plan for your {dailyHours || "available"} hours, then click &ldquo;Save to timetable&rdquo; on the reply.
            </p>
          </div>
        ) : (
          <div className="space-y-4">
            <div className="divide-y divide-[#DDE2E8] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white dark:divide-[#283140] dark:border-[#283140] dark:bg-[#151B23]">
              {blocks.map((block) => (
                <div
                  key={block.id}
                  className="flex min-h-[60px] items-center justify-between gap-3 px-4 py-3"
                >
                  <button
                    type="button"
                    onClick={() => onToggleBlock(block.id)}
                    className="flex min-w-0 flex-1 items-center gap-3.5 text-left"
                  >
                    <span
                      className={`flex h-6 w-6 shrink-0 items-center justify-center rounded-lg border transition-colors ${
                        block.completed
                          ? "border-[#0F5C6E] bg-[#0F5C6E] text-white dark:border-[#38A3B8] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                          : "border-[#B8C2CF] dark:border-[#3B475A]"
                      }`}
                    >
                      {block.completed && <Check className="h-3.5 w-3.5 stroke-[2.5]" />}
                    </span>
                    <div className="min-w-0">
                      <p
                        className={`truncate text-sm font-medium ${
                          block.completed
                            ? "text-[#525C6E] line-through dark:text-[#748298]"
                            : "text-[#141923] dark:text-[#E8EEF5]"
                        }`}
                      >
                        {block.task}
                      </p>
                      <p className="mt-0.5 font-mono text-xs tabular-nums text-[#525C6E] dark:text-[#93A0B4]">
                        {block.time}
                        <span aria-hidden="true"> · </span>
                        {block.type}
                        <span aria-hidden="true"> · </span>
                        {block.minutes} min
                      </p>
                    </div>
                  </button>

                  <button
                    type="button"
                    onClick={() => onDeleteBlock(block.id)}
                    aria-label="Delete study block"
                    className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl text-[#525C6E] hover:bg-[#EDF0F4] hover:text-red-600 dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
                  >
                    <Trash2 className="h-4 w-4" />
                  </button>
                </div>
              ))}
            </div>

            <div className="flex flex-wrap items-center justify-end gap-2">
              <button
                type="button"
                onClick={onResetChecks}
                className="min-h-[40px] rounded-xl border border-[#DDE2E8] bg-white px-4 text-xs font-medium text-[#525C6E] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#93A0B4]"
              >
                Uncheck All for Tomorrow
              </button>
              <button
                type="button"
                onClick={handleExport}
                className="inline-flex min-h-[40px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-4 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
              >
                <Download className="h-3.5 w-3.5" />
                <span>Download Timetable (.txt)</span>
              </button>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
