import React, { useEffect, useRef, useState } from "react";
import {
  ArrowUp,
  Check,
  Copy,
  EyeOff,
  Image as ImageIcon,
  Maximize2,
  Mic,
  Monitor,
  Settings,
  Sparkles,
  X,
} from "lucide-react";
import { AnkitaOrb } from "./AnkitaOrb";

interface FloatingAssistantProps {
  isStreaming: boolean;
  lastReply?: string;
  onSend: (text: string) => void;
  onOpenVoice: () => void;
  onOpenVision?: () => void;
  onOpenImageGen?: () => void;
  onOpenFullChat: () => void;
}

const FAB_SIZE = 56;
const EDGE_MARGIN = 14;
const POS_STORAGE_KEY = "ankita_fab_pos_v1";
const HIDDEN_STORAGE_KEY = "ankita_fab_hidden_v1";

function clampPos(x: number, y: number): { x: number; y: number } {
  if (typeof window === "undefined") return { x, y };
  const bottomSafe = window.innerWidth < 768 ? 72 : 20;
  const maxX = Math.max(EDGE_MARGIN, window.innerWidth - FAB_SIZE - EDGE_MARGIN);
  const maxY = Math.max(64, window.innerHeight - FAB_SIZE - bottomSafe);
  return {
    x: Math.min(Math.max(EDGE_MARGIN, x), maxX),
    y: Math.min(Math.max(64, y), maxY),
  };
}

function getDefaultPos(): { x: number; y: number } {
  if (typeof window === "undefined") return { x: 24, y: 24 };
  const bottomSafe = window.innerWidth < 768 ? 76 : 24;
  return clampPos(
    window.innerWidth - FAB_SIZE - 18,
    window.innerHeight - FAB_SIZE - bottomSafe
  );
}

function loadSavedPos(): { x: number; y: number } {
  try {
    const raw = localStorage.getItem(POS_STORAGE_KEY);
    if (!raw) return getDefaultPos();
    const parsed = JSON.parse(raw) as { x?: number; y?: number };
    if (typeof parsed.x === "number" && typeof parsed.y === "number") {
      return clampPos(parsed.x, parsed.y);
    }
  } catch {
    // Ignore storage errors
  }
  return getDefaultPos();
}

export function FloatingAssistant({
  isStreaming,
  lastReply,
  onSend,
  onOpenVoice,
  onOpenVision,
  onOpenImageGen,
  onOpenFullChat,
}: FloatingAssistantProps) {
  const [open, setOpen] = useState(false);
  const [hidden, setHidden] = useState(() => {
    try {
      return localStorage.getItem(HIDDEN_STORAGE_KEY) === "1";
    } catch {
      return false;
    }
  });
  const [pos, setPos] = useState<{ x: number; y: number }>(() => loadSavedPos());
  const [isDragging, setIsDragging] = useState(false);
  const [draft, setDraft] = useState("");
  const [copied, setCopied] = useState(false);

  const inputRef = useRef<HTMLInputElement>(null);
  const dragRef = useRef<{
    pointerId: number;
    startX: number;
    startY: number;
    origX: number;
    origY: number;
    moved: boolean;
  } | null>(null);

  // Re-clamp bubble when viewport resizes or rotates
  useEffect(() => {
    const onResize = () => {
      setPos((prev) => clampPos(prev.x, prev.y));
    };
    window.addEventListener("resize", onResize);
    return () => window.removeEventListener("resize", onResize);
  }, []);

  // Global Alt+A shortcut to summon or unhide the assistant anywhere
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.altKey && (e.key === "a" || e.key === "A")) {
        e.preventDefault();
        setHidden(false);
        try {
          localStorage.removeItem(HIDDEN_STORAGE_KEY);
        } catch {
          // Ignore
        }
        setOpen((prev) => !prev);
      } else if (e.key === "Escape" && open) {
        setOpen(false);
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [open]);

  useEffect(() => {
    if (open) {
      window.setTimeout(() => inputRef.current?.focus(), 60);
    }
  }, [open]);

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const clean = draft.trim();
    if (!clean) return;
    setDraft("");
    onSend(clean);
  };

  const handleCopyLast = () => {
    if (!lastReply) return;
    void navigator.clipboard?.writeText(lastReply.replace(/[#*_`>]/g, "").trim());
    setCopied(true);
    window.setTimeout(() => setCopied(false), 1500);
  };

  const runQuickAction = (cmd: string) => {
    setDraft("");
    onSend(cmd);
  };

  const handleHide = () => {
    setOpen(false);
    setHidden(true);
    try {
      localStorage.setItem(HIDDEN_STORAGE_KEY, "1");
    } catch {
      // Ignore
    }
  };

  const fabBtnRef = useRef<HTMLButtonElement>(null);
  const posRef = useRef(pos);
  const touchDraggingRef = useRef(false);
  const ignoreClickRef = useRef(false);
  const clickGuardTimerRef = useRef<number | null>(null);

  useEffect(() => {
    posRef.current = pos;
  }, [pos]);

  useEffect(() => {
    return () => {
      if (clickGuardTimerRef.current !== null) {
        window.clearTimeout(clickGuardTimerRef.current);
      }
    };
  }, []);

  const guardSyntheticClick = () => {
    ignoreClickRef.current = true;
    if (clickGuardTimerRef.current !== null) {
      window.clearTimeout(clickGuardTimerRef.current);
    }
    clickGuardTimerRef.current = window.setTimeout(() => {
      ignoreClickRef.current = false;
      touchDraggingRef.current = false;
      clickGuardTimerRef.current = null;
    }, 350);
  };

  const handlePointerDown = (e: React.PointerEvent<HTMLButtonElement>) => {
    e.currentTarget.setPointerCapture(e.pointerId);
    dragRef.current = {
      pointerId: e.pointerId,
      startX: e.clientX,
      startY: e.clientY,
      origX: posRef.current.x,
      origY: posRef.current.y,
      moved: false,
    };
  };

  const handlePointerMove = (e: React.PointerEvent<HTMLButtonElement>) => {
    const drag = dragRef.current;
    if (!drag || drag.pointerId !== e.pointerId) return;
    const dx = e.clientX - drag.startX;
    const dy = e.clientY - drag.startY;
    if (!drag.moved && Math.hypot(dx, dy) > 6) {
      drag.moved = true;
      setIsDragging(true);
    }
    if (drag.moved) {
      const next = clampPos(drag.origX + dx, drag.origY + dy);
      posRef.current = next;
      setPos(next);
    }
  };

  const handlePointerUp = (e: React.PointerEvent<HTMLButtonElement>) => {
    const drag = dragRef.current;
    if (!drag || drag.pointerId !== e.pointerId) return;
    dragRef.current = null;
    try {
      e.currentTarget.releasePointerCapture(e.pointerId);
    } catch {
      // Ignore
    }
    if (drag.moved) {
      setIsDragging(false);
      const next = clampPos(
        drag.origX + (e.clientX - drag.startX),
        drag.origY + (e.clientY - drag.startY)
      );
      posRef.current = next;
      setPos(next);
      guardSyntheticClick();
      try {
        localStorage.setItem(POS_STORAGE_KEY, JSON.stringify(next));
      } catch {
        // Ignore
      }
    }
  };

  const handlePointerCancel = (e: React.PointerEvent<HTMLButtonElement>) => {
    const drag = dragRef.current;
    if (!drag || drag.pointerId !== e.pointerId) return;
    dragRef.current = null;
    try {
      e.currentTarget.releasePointerCapture(e.pointerId);
    } catch {
      // Ignore
    }
    setIsDragging(false);
    guardSyntheticClick();
  };

  // Explicit non-passive touch drag handlers bound once for smooth Android Chrome dragging
  useEffect(() => {
    const btn = fabBtnRef.current;
    if (!btn) return;
    let active = false;
    let startX = 0;
    let startY = 0;
    let origX = 0;
    let origY = 0;
    let moved = false;

    const onTouchStart = (e: TouchEvent) => {
      const t = e.touches[0];
      if (!t) return;
      active = true;
      startX = t.clientX;
      startY = t.clientY;
      origX = posRef.current.x;
      origY = posRef.current.y;
      moved = false;
      touchDraggingRef.current = false;
    };

    const onTouchMove = (e: TouchEvent) => {
      if (!active) return;
      const t = e.touches[0];
      if (!t) return;
      const dx = t.clientX - startX;
      const dy = t.clientY - startY;
      if (!moved && Math.hypot(dx, dy) > 6) {
        moved = true;
        touchDraggingRef.current = true;
        setIsDragging(true);
      }
      if (moved) {
        e.preventDefault();
        const next = clampPos(origX + dx, origY + dy);
        posRef.current = next;
        setPos(next);
      }
    };

    const onTouchEnd = (e: TouchEvent) => {
      if (!active) return;
      active = false;
      if (moved) {
        const t = e.changedTouches[0];
        const next = t
          ? clampPos(origX + (t.clientX - startX), origY + (t.clientY - startY))
          : posRef.current;
        posRef.current = next;
        setPos(next);
        setIsDragging(false);
        try {
          localStorage.setItem(POS_STORAGE_KEY, JSON.stringify(next));
        } catch {
          // Ignore
        }
      } else {
        setOpen((prev) => !prev);
      }
      guardSyntheticClick();
    };

    const onTouchCancel = () => {
      if (!active) return;
      active = false;
      moved = false;
      setIsDragging(false);
      guardSyntheticClick();
    };

    btn.addEventListener("touchstart", onTouchStart, { passive: true });
    btn.addEventListener("touchmove", onTouchMove, { passive: false });
    btn.addEventListener("touchend", onTouchEnd);
    btn.addEventListener("touchcancel", onTouchCancel);
    return () => {
      btn.removeEventListener("touchstart", onTouchStart);
      btn.removeEventListener("touchmove", onTouchMove);
      btn.removeEventListener("touchend", onTouchEnd);
      btn.removeEventListener("touchcancel", onTouchCancel);
    };
  }, [hidden, open]);

  if (hidden && !open) return null;

  const openOnLeft = typeof window !== "undefined" && pos.x < window.innerWidth / 2;
  const openBelow = typeof window !== "undefined" && pos.y < 320;

  return (
    <div className="pointer-events-none fixed inset-0 z-40">
      {open && (
        <div
          role="dialog"
          aria-label="Ankita quick assistant"
          className={`pointer-events-auto ankita-sheet-in fixed w-[336px] max-w-[calc(100vw-2rem)] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white/95 shadow-[0_24px_60px_-14px_rgba(34,211,238,0.3)] backdrop-blur-xl dark:border-[#1E2940] dark:bg-[#0B101B]/95 ${
            openOnLeft ? "left-4" : "right-4"
          } ${openBelow ? "top-20" : "bottom-[76px] md:bottom-20"}`}
        >
          <div className="h-[2.5px] w-full bg-gradient-to-r from-[#22D3EE] via-[#A855F7] to-[#3B82F6]" />

          <div className="flex items-center justify-between border-b border-[#EDF0F4] px-3.5 py-2.5 dark:border-[#1E2940]">
            <div className="flex items-center gap-2">
              <AnkitaOrb state={isStreaming ? "thinking" : "idle"} size="xs" />
              <div>
                <p className="font-display text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Ankita Assistant
                </p>
                <p className="text-[10px] text-[#525C6E] dark:text-[#94A3B8]">
                  {isStreaming ? "Working..." : "Drag bubble to move · Alt+A anytime"}
                </p>
              </div>
            </div>
            <div className="flex items-center gap-1">
              <button
                type="button"
                onClick={handleHide}
                title="Hide floating shortcut"
                aria-label="Hide floating assistant button"
                className="flex h-7 w-7 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
              >
                <EyeOff className="h-3.5 w-3.5" />
              </button>
              <button
                type="button"
                onClick={() => {
                  setOpen(false);
                  onOpenFullChat();
                }}
                aria-label="Expand to full chat"
                className="flex h-7 w-7 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
              >
                <Maximize2 className="h-3.5 w-3.5" />
              </button>
              <button
                type="button"
                onClick={() => setOpen(false)}
                aria-label="Close mini assistant"
                className="flex h-7 w-7 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#94A3B8] dark:hover:bg-[#121A2B]"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
          </div>

          <div className="flex flex-wrap gap-1.5 border-b border-[#EDF0F4] px-3 py-2.5 dark:border-[#1E2940]">
            <button
              type="button"
              onClick={() => {
                setOpen(false);
                onOpenVoice();
              }}
              className="inline-flex items-center gap-1 rounded-lg bg-[#E6F2F4] px-2.5 py-1 text-[11px] font-medium text-[#0F5C6E] hover:opacity-90 dark:bg-[#121A2B] dark:text-[#22D3EE]"
            >
              <Mic className="h-3 w-3" />
              <span>Talk Live</span>
            </button>
            {onOpenVision && (
              <button
                type="button"
                onClick={() => {
                  setOpen(false);
                  onOpenVision();
                }}
                className="inline-flex items-center gap-1 rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 py-1 text-[11px] font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#E2E8F0] dark:hover:bg-[#121A2B]"
              >
                <Monitor className="h-3 w-3" />
                <span>Ask Screen</span>
              </button>
            )}
            {onOpenImageGen && (
              <button
                type="button"
                onClick={() => {
                  setOpen(false);
                  onOpenImageGen();
                }}
                className="inline-flex items-center gap-1 rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 py-1 text-[11px] font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#E2E8F0] dark:hover:bg-[#121A2B]"
              >
                <ImageIcon className="h-3 w-3" />
                <span>Image</span>
              </button>
            )}
            <button
              type="button"
              onClick={() => setDraft("@Research ")}
              className="inline-flex items-center gap-1 rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 py-1 text-[11px] font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#E2E8F0] dark:hover:bg-[#121A2B]"
            >
              <Sparkles className="h-3 w-3" />
              <span>Research</span>
            </button>
            <button
              type="button"
              onClick={() => runQuickAction("@Settings wifi")}
              className="inline-flex items-center gap-1 rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 py-1 text-[11px] font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#E2E8F0] dark:hover:bg-[#121A2B]"
            >
              <Settings className="h-3 w-3" />
              <span>Wi-Fi</span>
            </button>
          </div>

          <div className="max-h-36 overflow-y-auto px-3.5 py-3 text-xs leading-relaxed text-[#525C6E] subtle-scroll dark:text-[#CBD5E1]">
            {lastReply ? (
              <div className="space-y-1.5">
                <p className="line-clamp-5">{lastReply.replace(/[#*_`>]/g, "")}</p>
                <button
                  type="button"
                  onClick={handleCopyLast}
                  className="inline-flex items-center gap-1 text-[10px] font-medium text-[#0F5C6E] hover:underline dark:text-[#22D3EE]"
                >
                  {copied ? (
                    <>
                      <Check className="h-3 w-3" />
                      <span>Copied</span>
                    </>
                  ) : (
                    <>
                      <Copy className="h-3 w-3" />
                      <span>Copy reply</span>
                    </>
                  )}
                </button>
              </div>
            ) : (
              <p>
                Ask anything or run{" "}
                <span className="font-mono text-[11px] text-[#0F5C6E] dark:text-[#22D3EE]">
                  @Research
                </span>
                ,{" "}
                <span className="font-mono text-[11px] text-[#0F5C6E] dark:text-[#22D3EE]">
                  @Docs
                </span>
                , or{" "}
                <span className="font-mono text-[11px] text-[#0F5C6E] dark:text-[#22D3EE]">
                  @Image
                </span>
                .
              </p>
            )}
          </div>

          <form
            onSubmit={handleSubmit}
            className="flex items-center gap-1.5 border-t border-[#EDF0F4] p-2.5 dark:border-[#1E2940]"
          >
            <button
              type="button"
              onClick={() => {
                setOpen(false);
                onOpenVoice();
              }}
              aria-label="Open Live Voice"
              className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#121A2B] dark:text-[#22D3EE]"
            >
              <Mic className="h-4 w-4" />
            </button>
            <input
              ref={inputRef}
              type="text"
              value={draft}
              onChange={(e) => setDraft(e.target.value)}
              placeholder="Ask Ankita or @command..."
              className="min-h-[36px] min-w-0 flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
            />
            <button
              type="submit"
              disabled={!draft.trim()}
              aria-label="Send mini command"
              className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-gradient-to-r from-[#0891B2] to-[#7C3AED] text-white disabled:opacity-40"
            >
              <ArrowUp className="h-4 w-4" />
            </button>
          </form>
        </div>
      )}

      {/* Draggable / movable shortcut orb */}
      <div
        className="pointer-events-auto fixed left-0 top-0"
        style={{
          transform: `translate3d(${Math.round(pos.x)}px, ${Math.round(pos.y)}px, 0)`,
        }}
      >
        <button
          ref={fabBtnRef}
          type="button"
          onPointerDown={(e) => {
            if (e.pointerType === "touch") return;
            handlePointerDown(e);
          }}
          onPointerMove={(e) => {
            if (e.pointerType === "touch") return;
            handlePointerMove(e);
          }}
          onPointerUp={(e) => {
            if (e.pointerType === "touch") return;
            handlePointerUp(e);
          }}
          onPointerCancel={(e) => {
            if (e.pointerType === "touch") return;
            handlePointerCancel(e);
          }}
          onClick={() => {
            if (ignoreClickRef.current || touchDraggingRef.current) return;
            setOpen((prev) => !prev);
          }}
          aria-label={open ? "Close floating Ankita assistant" : "Open or drag floating Ankita assistant"}
          title="Tap to open · Drag to move anywhere"
          className={`flex h-14 w-14 touch-none select-none items-center justify-center rounded-full border border-white/20 bg-[#05070D] shadow-[0_12px_32px_-6px_rgba(34,211,238,0.45)] transition-shadow ${
            isDragging
              ? "cursor-grabbing scale-105 ring-2 ring-[#22D3EE]/70"
              : "cursor-grab hover:scale-105"
          }`}
        >
          <AnkitaOrb state={isStreaming ? "thinking" : "idle"} size="sm" />
        </button>
      </div>
    </div>
  );
}
