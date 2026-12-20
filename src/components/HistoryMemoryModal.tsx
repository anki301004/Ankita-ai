import React, { useMemo, useRef, useState } from "react";
import {
  Brain,
  Check,
  Download,
  History,
  MessageSquarePlus,
  Pencil,
  Search,
  Trash2,
  Upload,
  X,
} from "lucide-react";
import { getAgentById } from "../lib/agents";
import type { ChatThread, MemoryCategory, MemoryItem } from "../types";

interface HistoryMemoryModalProps {
  threads: ChatThread[];
  activeThreadId: string;
  memories: MemoryItem[];
  initialTab?: "history" | "memory";
  onSelectThread: (id: string) => void;
  onNewThread: () => void;
  onRenameThread: (id: string, title: string) => void;
  onDeleteThread: (id: string) => void;
  onClearAllThreads: () => void;
  onAddMemory: (text: string, category: MemoryCategory) => void;
  onUpdateMemory: (id: string, text: string, category: MemoryCategory) => void;
  onDeleteMemory: (id: string) => void;
  onClearAllMemories: () => void;
  onExportJsonBackup: () => void;
  onImportJsonBackup: (file: File) => Promise<{ ok: boolean; message: string }>;
  onClose: () => void;
}

const MEMORY_CATEGORIES: MemoryCategory[] = [
  "Profile",
  "Preference",
  "Goal",
  "Fact",
];

function formatRelativeTime(ts: number): string {
  const diffMs = Math.max(0, Date.now() - ts);
  const mins = Math.floor(diffMs / 60000);
  if (mins < 1) return "Just now";
  if (mins < 60) return `${mins}m ago`;
  const hrs = Math.floor(mins / 60);
  if (hrs < 24) return `${hrs}h ago`;
  try {
    return new Date(ts).toLocaleDateString([], {
      day: "numeric",
      month: "short",
    });
  } catch {
    return "";
  }
}

export function HistoryMemoryModal({
  threads,
  activeThreadId,
  memories,
  initialTab = "history",
  onSelectThread,
  onNewThread,
  onRenameThread,
  onDeleteThread,
  onClearAllThreads,
  onAddMemory,
  onUpdateMemory,
  onDeleteMemory,
  onClearAllMemories,
  onExportJsonBackup,
  onImportJsonBackup,
  onClose,
}: HistoryMemoryModalProps) {
  const [tab, setTab] = useState<"history" | "memory">(initialTab);
  const [threadQuery, setThreadQuery] = useState("");
  const [editingThreadId, setEditingThreadId] = useState<string | null>(null);
  const [editingThreadTitle, setEditingThreadTitle] = useState("");
  const [confirmDeleteThreadId, setConfirmDeleteThreadId] = useState<string | null>(null);
  const [confirmClearThreads, setConfirmClearThreads] = useState(false);

  const [newMemoryText, setNewMemoryText] = useState("");
  const [newMemoryCategory, setNewMemoryCategory] = useState<MemoryCategory>("Fact");
  const [editingMemoryId, setEditingMemoryId] = useState<string | null>(null);
  const [editingMemoryText, setEditingMemoryText] = useState("");
  const [editingMemoryCategory, setEditingMemoryCategory] = useState<MemoryCategory>("Fact");
  const [confirmDeleteMemoryId, setConfirmDeleteMemoryId] = useState<string | null>(null);
  const [confirmClearMemories, setConfirmClearMemories] = useState(false);

  const [importStatus, setImportStatus] = useState<{
    ok: boolean;
    message: string;
  } | null>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);

  const filteredThreads = useMemo(() => {
    const q = threadQuery.trim().toLowerCase();
    const sorted = [...threads].sort((a, b) => b.updatedAt - a.updatedAt);
    if (!q) return sorted;
    return sorted.filter((t) => {
      if (t.title.toLowerCase().includes(q)) return true;
      return t.messages.some((m) => m.content.toLowerCase().includes(q));
    });
  }, [threads, threadQuery]);

  const handleSaveThreadRename = (id: string) => {
    const clean = editingThreadTitle.trim();
    if (clean) onRenameThread(id, clean);
    setEditingThreadId(null);
    setEditingThreadTitle("");
  };

  const handleAddMemorySubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const clean = newMemoryText.trim();
    if (!clean) return;
    onAddMemory(clean, newMemoryCategory);
    setNewMemoryText("");
  };

  const handleSaveMemoryEdit = (id: string) => {
    const clean = editingMemoryText.trim();
    if (clean) onUpdateMemory(id, clean, editingMemoryCategory);
    setEditingMemoryId(null);
    setEditingMemoryText("");
  };

  const handleFileChange = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = "";
    if (!file) return;
    setImportStatus(null);
    const result = await onImportJsonBackup(file);
    setImportStatus(result);
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label="Chat history and saved memory"
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-3 sm:p-5"
    >
      <div className="flex max-h-[88vh] w-full max-w-2xl flex-col overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white shadow-2xl dark:border-[#283140] dark:bg-[#151B23]">
        {/* Header */}
        <div className="flex items-center justify-between border-b border-[#DDE2E8] px-4 py-3.5 dark:border-[#283140] sm:px-5">
          <div>
            <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
              History &amp; Memory
            </h2>
            <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
              Stored privately on this device. Edit or delete anything anytime.
            </p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close history and memory"
            className="flex h-10 w-10 items-center justify-center rounded-xl text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
          >
            <X className="h-5 w-5" />
          </button>
        </div>

        {/* Tabs */}
        <div className="flex items-center gap-1 border-b border-[#DDE2E8] bg-[#F6F7F9] px-4 py-2 dark:border-[#283140] dark:bg-[#0D1117] sm:px-5">
          <button
            type="button"
            onClick={() => {
              setTab("history");
              setConfirmClearMemories(false);
            }}
            className={`inline-flex min-h-[38px] items-center gap-2 rounded-xl px-3.5 text-xs font-semibold transition-colors ${
              tab === "history"
                ? "bg-white text-[#0F5C6E] shadow-xs dark:bg-[#151B23] dark:text-[#38A3B8]"
                : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
            }`}
          >
            <History className="h-3.5 w-3.5" />
            <span>Chat History</span>
            <span className="font-mono text-[11px] opacity-75">{threads.length}</span>
          </button>
          <button
            type="button"
            onClick={() => {
              setTab("memory");
              setConfirmClearThreads(false);
            }}
            className={`inline-flex min-h-[38px] items-center gap-2 rounded-xl px-3.5 text-xs font-semibold transition-colors ${
              tab === "memory"
                ? "bg-white text-[#0F5C6E] shadow-xs dark:bg-[#151B23] dark:text-[#38A3B8]"
                : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
            }`}
          >
            <Brain className="h-3.5 w-3.5" />
            <span>Saved Memories</span>
            <span className="font-mono text-[11px] opacity-75">{memories.length}</span>
          </button>
        </div>

        {/* Body */}
        <div className="min-h-0 flex-1 overflow-y-auto px-4 py-4 subtle-scroll sm:px-5">
          {tab === "history" ? (
            <div className="space-y-4">
              <div className="flex flex-col gap-2 sm:flex-row sm:items-center">
                <div className="relative flex-1">
                  <Search className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-[#525C6E] dark:text-[#93A0B4]" />
                  <input
                    type="text"
                    value={threadQuery}
                    onChange={(e) => setThreadQuery(e.target.value)}
                    placeholder="Search saved chats..."
                    className="min-h-[42px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] pr-3 pl-9 text-sm text-[#141923] placeholder:text-[#6B7689] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5] dark:focus:border-[#38A3B8]"
                  />
                </div>
                <button
                  type="button"
                  onClick={() => {
                    onNewThread();
                    onClose();
                  }}
                  className="inline-flex min-h-[42px] shrink-0 items-center justify-center gap-1.5 rounded-xl bg-[#0F5C6E] px-4 text-xs font-semibold text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117] dark:hover:bg-[#52B6CA]"
                >
                  <MessageSquarePlus className="h-4 w-4" />
                  <span>New Chat</span>
                </button>
              </div>

              {filteredThreads.length === 0 ? (
                <p className="rounded-xl border border-dashed border-[#DDE2E8] px-4 py-8 text-center text-sm text-[#525C6E] dark:border-[#283140] dark:text-[#93A0B4]">
                  No matching chats found.
                </p>
              ) : (
                <ul className="space-y-2">
                  {filteredThreads.map((thread) => {
                    const isActive = thread.id === activeThreadId;
                    const isEditing = editingThreadId === thread.id;
                    const isConfirmingDelete = confirmDeleteThreadId === thread.id;
                    const msgCount = thread.messages.filter(
                      (m) => m.id !== "greeting-initial"
                    ).length;
                    const agentInfo = thread.agentId
                      ? getAgentById(thread.agentId)
                      : null;

                    return (
                      <li
                        key={thread.id}
                        className={`rounded-xl border p-3 transition-colors ${
                          isActive
                            ? "border-[#0F5C6E] bg-[#E6F2F4]/50 dark:border-[#38A3B8] dark:bg-[#132C34]/50"
                            : "border-[#DDE2E8] bg-white hover:border-[#0F5C6E]/40 dark:border-[#283140] dark:bg-[#0D1117]"
                        }`}
                      >
                        {isEditing ? (
                          <div className="flex items-center gap-2">
                            <input
                              type="text"
                              autoFocus
                              maxLength={80}
                              value={editingThreadTitle}
                              onChange={(e) => setEditingThreadTitle(e.target.value)}
                              onKeyDown={(e) => {
                                if (e.key === "Enter") handleSaveThreadRename(thread.id);
                                if (e.key === "Escape") setEditingThreadId(null);
                              }}
                              className="min-h-[38px] flex-1 rounded-lg border border-[#0F5C6E] bg-white px-3 text-sm text-[#141923] focus:outline-none dark:border-[#38A3B8] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                            />
                            <button
                              type="button"
                              onClick={() => handleSaveThreadRename(thread.id)}
                              className="inline-flex min-h-[38px] items-center gap-1 rounded-lg bg-[#0F5C6E] px-3 text-xs font-medium text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                            >
                              <Check className="h-3.5 w-3.5" />
                              <span>Save</span>
                            </button>
                            <button
                              type="button"
                              onClick={() => setEditingThreadId(null)}
                              className="inline-flex min-h-[38px] items-center rounded-lg border border-[#DDE2E8] px-2.5 text-xs text-[#525C6E] dark:border-[#283140] dark:text-[#93A0B4]"
                            >
                              Cancel
                            </button>
                          </div>
                        ) : (
                          <div className="flex items-center justify-between gap-3">
                            <button
                              type="button"
                              onClick={() => {
                                onSelectThread(thread.id);
                                onClose();
                              }}
                              className="min-w-0 flex-1 text-left"
                            >
                              <p className="truncate text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
                                {thread.title || "Untitled chat"}
                              </p>
                              <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                                {msgCount} message{msgCount === 1 ? "" : "s"}
                                {agentInfo ? ` · ${agentInfo.shortLabel}` : ""}
                                {" · "}
                                {formatRelativeTime(thread.updatedAt)}
                                {isActive ? " · Open" : ""}
                              </p>
                            </button>
                            <div className="flex shrink-0 items-center gap-1">
                              <button
                                type="button"
                                aria-label="Rename chat"
                                onClick={() => {
                                  setEditingThreadId(thread.id);
                                  setEditingThreadTitle(thread.title);
                                  setConfirmDeleteThreadId(null);
                                }}
                                className="flex h-9 w-9 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
                              >
                                <Pencil className="h-3.5 w-3.5" />
                              </button>
                              {isConfirmingDelete ? (
                                <button
                                  type="button"
                                  onClick={() => {
                                    onDeleteThread(thread.id);
                                    setConfirmDeleteThreadId(null);
                                  }}
                                  className="min-h-[34px] rounded-lg bg-rose-600 px-2.5 text-xs font-semibold text-white hover:bg-rose-700"
                                >
                                  Confirm
                                </button>
                              ) : (
                                <button
                                  type="button"
                                  aria-label="Delete chat"
                                  onClick={() => {
                                    setConfirmDeleteThreadId(thread.id);
                                    setConfirmClearThreads(false);
                                  }}
                                  className="flex h-9 w-9 items-center justify-center rounded-lg text-[#525C6E] hover:bg-rose-50 hover:text-rose-600 dark:text-[#93A0B4] dark:hover:bg-rose-950/40 dark:hover:text-rose-400"
                                >
                                  <Trash2 className="h-3.5 w-3.5" />
                                </button>
                              )}
                            </div>
                          </div>
                        )}
                      </li>
                    );
                  })}
                </ul>
              )}

              {threads.length > 0 && (
                <div className="flex items-center justify-between border-t border-[#EDF0F4] pt-3 dark:border-[#232C3A]">
                  <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
                    Up to 40 chats kept locally.
                  </p>
                  {confirmClearThreads ? (
                    <div className="flex items-center gap-2">
                      <button
                        type="button"
                        onClick={() => setConfirmClearThreads(false)}
                        className="min-h-[34px] rounded-lg border border-[#DDE2E8] px-3 text-xs text-[#525C6E] dark:border-[#283140] dark:text-[#93A0B4]"
                      >
                        Cancel
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          onClearAllThreads();
                          setConfirmClearThreads(false);
                        }}
                        className="min-h-[34px] rounded-lg bg-rose-600 px-3 text-xs font-semibold text-white hover:bg-rose-700"
                      >
                        Confirm Clear All
                      </button>
                    </div>
                  ) : (
                    <button
                      type="button"
                      onClick={() => {
                        setConfirmClearThreads(true);
                        setConfirmDeleteThreadId(null);
                      }}
                      className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg px-2.5 text-xs font-medium text-rose-600 hover:bg-rose-50 dark:text-rose-400 dark:hover:bg-rose-950/30"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                      <span>Clear All History</span>
                    </button>
                  )}
                </div>
              )}
            </div>
          ) : (
            <div className="space-y-5">
              <p className="text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                Every saved memory below is shared with Ankita&apos;s specialists and
                Live Voice so answers stay personal. Delete a memory and it is
                forgotten immediately. You can also type{" "}
                <code className="font-mono text-[#0F5C6E] dark:text-[#38A3B8]">
                  remember ...
                </code>{" "}
                or{" "}
                <code className="font-mono text-[#0F5C6E] dark:text-[#38A3B8]">
                  forget ...
                </code>{" "}
                in chat.
              </p>

              {/* Add memory form */}
              <form
                onSubmit={handleAddMemorySubmit}
                className="space-y-2 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 dark:border-[#283140] dark:bg-[#0D1117]"
              >
                <div className="flex flex-col gap-2 sm:flex-row">
                  <select
                    value={newMemoryCategory}
                    onChange={(e) =>
                      setNewMemoryCategory(e.target.value as MemoryCategory)
                    }
                    aria-label="Memory category"
                    className="min-h-[42px] rounded-xl border border-[#DDE2E8] bg-white px-3 text-xs font-medium text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                  >
                    {MEMORY_CATEGORIES.map((cat) => (
                      <option key={cat} value={cat}>
                        {cat}
                      </option>
                    ))}
                  </select>
                  <input
                    type="text"
                    maxLength={240}
                    value={newMemoryText}
                    onChange={(e) => setNewMemoryText(e.target.value)}
                    placeholder="e.g. Prefer short Hinglish explanations"
                    className="min-h-[42px] flex-1 rounded-xl border border-[#DDE2E8] bg-white px-3 text-sm text-[#141923] placeholder:text-[#6B7689] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                  />
                  <button
                    type="submit"
                    disabled={!newMemoryText.trim()}
                    className="min-h-[42px] shrink-0 rounded-xl bg-[#0F5C6E] px-4 text-xs font-semibold text-white hover:bg-[#0B4654] disabled:opacity-40 dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  >
                    Save
                  </button>
                </div>
              </form>

              {/* Saved memory list */}
              {memories.length === 0 ? (
                <p className="rounded-xl border border-dashed border-[#DDE2E8] px-4 py-7 text-center text-sm text-[#525C6E] dark:border-[#283140] dark:text-[#93A0B4]">
                  No memories saved yet. Add preferences, goals, or facts above.
                </p>
              ) : (
                <ul className="space-y-2">
                  {memories.map((item) => {
                    const isEditing = editingMemoryId === item.id;
                    const isConfirming = confirmDeleteMemoryId === item.id;
                    return (
                      <li
                        key={item.id}
                        className="rounded-xl border border-[#DDE2E8] bg-white p-3 dark:border-[#283140] dark:bg-[#0D1117]"
                      >
                        {isEditing ? (
                          <div className="space-y-2">
                            <div className="flex flex-col gap-2 sm:flex-row">
                              <select
                                value={editingMemoryCategory}
                                onChange={(e) =>
                                  setEditingMemoryCategory(
                                    e.target.value as MemoryCategory
                                  )
                                }
                                className="min-h-[38px] rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 text-xs font-medium text-[#141923] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                              >
                                {MEMORY_CATEGORIES.map((cat) => (
                                  <option key={cat} value={cat}>
                                    {cat}
                                  </option>
                                ))}
                              </select>
                              <input
                                type="text"
                                autoFocus
                                maxLength={240}
                                value={editingMemoryText}
                                onChange={(e) => setEditingMemoryText(e.target.value)}
                                onKeyDown={(e) => {
                                  if (e.key === "Enter") handleSaveMemoryEdit(item.id);
                                  if (e.key === "Escape") setEditingMemoryId(null);
                                }}
                                className="min-h-[38px] flex-1 rounded-lg border border-[#0F5C6E] bg-white px-3 text-sm text-[#141923] focus:outline-none dark:border-[#38A3B8] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                              />
                            </div>
                            <div className="flex justify-end gap-2">
                              <button
                                type="button"
                                onClick={() => setEditingMemoryId(null)}
                                className="min-h-[32px] rounded-lg border border-[#DDE2E8] px-3 text-xs text-[#525C6E] dark:border-[#283140] dark:text-[#93A0B4]"
                              >
                                Cancel
                              </button>
                              <button
                                type="button"
                                onClick={() => handleSaveMemoryEdit(item.id)}
                                className="min-h-[32px] rounded-lg bg-[#0F5C6E] px-3 text-xs font-medium text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                              >
                                Save
                              </button>
                            </div>
                          </div>
                        ) : (
                          <div className="flex items-start justify-between gap-3">
                            <div className="min-w-0 flex-1">
                              <p className="text-sm text-[#141923] dark:text-[#E8EEF5]">
                                {item.text}
                              </p>
                              <p className="mt-1 text-[11px] text-[#525C6E] dark:text-[#93A0B4]">
                                {item.category} · {formatRelativeTime(item.createdAt)}
                              </p>
                            </div>
                            <div className="flex shrink-0 items-center gap-1">
                              <button
                                type="button"
                                aria-label="Edit memory"
                                onClick={() => {
                                  setEditingMemoryId(item.id);
                                  setEditingMemoryText(item.text);
                                  setEditingMemoryCategory(item.category);
                                  setConfirmDeleteMemoryId(null);
                                }}
                                className="flex h-9 w-9 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
                              >
                                <Pencil className="h-3.5 w-3.5" />
                              </button>
                              {isConfirming ? (
                                <button
                                  type="button"
                                  onClick={() => {
                                    onDeleteMemory(item.id);
                                    setConfirmDeleteMemoryId(null);
                                  }}
                                  className="min-h-[34px] rounded-lg bg-rose-600 px-2.5 text-xs font-semibold text-white hover:bg-rose-700"
                                >
                                  Confirm
                                </button>
                              ) : (
                                <button
                                  type="button"
                                  aria-label="Delete memory"
                                  onClick={() => {
                                    setConfirmDeleteMemoryId(item.id);
                                    setConfirmClearMemories(false);
                                  }}
                                  className="flex h-9 w-9 items-center justify-center rounded-lg text-[#525C6E] hover:bg-rose-50 hover:text-rose-600 dark:text-[#93A0B4] dark:hover:bg-rose-950/40 dark:hover:text-rose-400"
                                >
                                  <Trash2 className="h-3.5 w-3.5" />
                                </button>
                              )}
                            </div>
                          </div>
                        )}
                      </li>
                    );
                  })}
                </ul>
              )}

              {memories.length > 0 && (
                <div className="flex justify-end border-t border-[#EDF0F4] pt-2 dark:border-[#232C3A]">
                  {confirmClearMemories ? (
                    <div className="flex items-center gap-2">
                      <button
                        type="button"
                        onClick={() => setConfirmClearMemories(false)}
                        className="min-h-[34px] rounded-lg border border-[#DDE2E8] px-3 text-xs text-[#525C6E] dark:border-[#283140] dark:text-[#93A0B4]"
                      >
                        Cancel
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          onClearAllMemories();
                          setConfirmClearMemories(false);
                        }}
                        className="min-h-[34px] rounded-lg bg-rose-600 px-3 text-xs font-semibold text-white hover:bg-rose-700"
                      >
                        Confirm Clear All
                      </button>
                    </div>
                  ) : (
                    <button
                      type="button"
                      onClick={() => {
                        setConfirmClearMemories(true);
                        setConfirmDeleteMemoryId(null);
                      }}
                      className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg px-2.5 text-xs font-medium text-rose-600 hover:bg-rose-50 dark:text-rose-400 dark:hover:bg-rose-950/30"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                      <span>Clear All Memories</span>
                    </button>
                  )}
                </div>
              )}

              {/* Portable Backup section (free Drive / phone storage) */}
              <div className="rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3.5 dark:border-[#283140] dark:bg-[#0D1117]">
                <h3 className="text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
                  Backup &amp; Restore (.json)
                </h3>
                <p className="mt-1 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                  No sign-in or cloud database needed. Download a single backup file to
                  save in free Google Drive, iCloud, or phone storage, and restore it on
                  any device anytime.
                </p>
                <div className="mt-3 flex flex-wrap gap-2">
                  <button
                    type="button"
                    onClick={onExportJsonBackup}
                    className="inline-flex min-h-[40px] items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-3.5 text-xs font-semibold text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  >
                    <Download className="h-3.5 w-3.5" />
                    <span>Download Backup</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => fileInputRef.current?.click()}
                    className="inline-flex min-h-[40px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3.5 text-xs font-semibold text-[#141923] hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                  >
                    <Upload className="h-3.5 w-3.5" />
                    <span>Restore Backup</span>
                  </button>
                  <input
                    ref={fileInputRef}
                    type="file"
                    accept="application/json,.json"
                    className="hidden"
                    onChange={(e) => void handleFileChange(e)}
                  />
                </div>
                {importStatus && (
                  <p
                    className={`mt-2.5 text-xs font-medium ${
                      importStatus.ok
                        ? "text-emerald-700 dark:text-emerald-400"
                        : "text-rose-600 dark:text-rose-400"
                    }`}
                  >
                    {importStatus.message}
                  </p>
                )}
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
