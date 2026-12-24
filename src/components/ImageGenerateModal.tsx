import React, { useEffect, useState } from "react";
import {
  Check,
  Copy,
  Dices,
  Download,
  History,
  Image as ImageIcon,
  Loader2,
  RefreshCw,
  Send,
  Sparkles,
  Trash2,
  Wand2,
  X,
} from "lucide-react";
import { apiFetch } from "../lib/api";

export interface GeneratedImageItem {
  id: string;
  imageUrl: string;
  mimeType: string;
  prompt: string;
  promptUsed: string;
  style: string;
  aspectRatio: string;
  width: number;
  height: number;
  model: string;
  seed: number;
  createdAt: number;
}

interface ImageGenerateModalProps {
  open: boolean;
  initialPrompt?: string;
  onClose: () => void;
  onSendToChat?: (item: GeneratedImageItem) => void;
  onNotify?: (message: string) => void;
}

const STYLE_PRESETS = [
  { id: "none", label: "Natural" },
  { id: "photorealistic", label: "Photorealistic" },
  { id: "anime", label: "Anime" },
  { id: "3d-render", label: "3D Render" },
  { id: "cyberpunk", label: "Cyberpunk" },
  { id: "minimalist", label: "Minimalist" },
  { id: "sketch", label: "Sketch" },
  { id: "logo", label: "Logo" },
] as const;

const ASPECT_RATIOS = [
  { id: "1:1", label: "1:1", hint: "Square" },
  { id: "16:9", label: "16:9", hint: "Wide" },
  { id: "9:16", label: "9:16", hint: "Portrait" },
  { id: "4:3", label: "4:3", hint: "Classic" },
  { id: "3:4", label: "3:4", hint: "Poster" },
] as const;

const MODEL_OPTIONS = [
  { id: "flux", label: "Flux", hint: "High detail" },
  { id: "turbo", label: "Turbo", hint: "Fast preview" },
  { id: "flux-anime", label: "Anime", hint: "Illustrated" },
] as const;

const QUICK_IDEAS = [
  "Futuristic electric sports bike on a rainy Tokyo street at night",
  "Minimalist geometric mountain sunrise app icon on matte dark navy",
  "Cozy wooden study desk with glowing laptop, warm lamp, rain outside",
  "Cute futuristic robot watering a glowing bonsai tree, 3D render",
];

const HISTORY_KEY = "ankita_generated_images_v1";
const MAX_HISTORY = 8;

function loadHistory(): GeneratedImageItem[] {
  try {
    const raw = localStorage.getItem(HISTORY_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.slice(0, MAX_HISTORY) : [];
  } catch {
    return [];
  }
}

function saveHistory(items: GeneratedImageItem[]) {
  try {
    // Store only the latest 4 full data URLs in localStorage to respect storage quotas
    const trimmed = items.slice(0, 4);
    localStorage.setItem(HISTORY_KEY, JSON.stringify(trimmed));
  } catch {
    // Quota exceeded — keep history in memory only
  }
}

export function ImageGenerateModal({
  open,
  initialPrompt = "",
  onClose,
  onSendToChat,
  onNotify,
}: ImageGenerateModalProps) {
  const [prompt, setPrompt] = useState(initialPrompt);
  const [style, setStyle] = useState<string>("photorealistic");
  const [aspectRatio, setAspectRatio] = useState<string>("1:1");
  const [model, setModel] = useState<string>("flux");
  const [seed, setSeed] = useState<number>(() => Math.floor(Math.random() * 99999999));

  const [generating, setGenerating] = useState(false);
  const [enhancing, setEnhancing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [currentImage, setCurrentImage] = useState<GeneratedImageItem | null>(null);
  const [history, setHistory] = useState<GeneratedImageItem[]>(() => loadHistory());
  const [copiedPrompt, setCopiedPrompt] = useState(false);
  const [copiedImg, setCopiedImg] = useState(false);

  useEffect(() => {
    if (open && initialPrompt.trim()) {
      setPrompt(initialPrompt.trim());
    }
  }, [open, initialPrompt]);

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [open, onClose]);

  if (!open) return null;

  const handleGenerate = async (customSeed?: number) => {
    const clean = prompt.trim();
    if (!clean) {
      setError("Describe the image you want to create first.");
      return;
    }

    const usedSeed =
      typeof customSeed === "number"
        ? customSeed
        : Math.floor(Math.random() * 99999999);
    setSeed(usedSeed);
    setError(null);
    setGenerating(true);

    try {
      const res = await apiFetch("/api/image/generate", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          prompt: clean,
          style,
          aspectRatio,
          model,
          seed: usedSeed,
        }),
      });
      const data = await res.json();
      if (!res.ok || !data?.imageUrl) {
        setError(data?.error || "Could not generate the image. Please try again.");
        return;
      }

      const item: GeneratedImageItem = {
        id: `img_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`,
        imageUrl: data.imageUrl,
        mimeType: data.mimeType || "image/jpeg",
        prompt: data.prompt || clean,
        promptUsed: data.promptUsed || clean,
        style: data.style || style,
        aspectRatio: data.aspectRatio || aspectRatio,
        width: data.width || 1024,
        height: data.height || 1024,
        model: data.model || model,
        seed: data.seed ?? usedSeed,
        createdAt: Date.now(),
      };

      setCurrentImage(item);
      setHistory((prev) => {
        const next = [item, ...prev.filter((h) => h.id !== item.id)].slice(0, MAX_HISTORY);
        saveHistory(next);
        return next;
      });
    } catch {
      setError("Network error while generating image. Check your connection and retry.");
    } finally {
      setGenerating(false);
    }
  };

  const handleEnhancePrompt = async () => {
    const clean = prompt.trim();
    if (!clean) {
      setError("Type a short idea first, then tap Enhance.");
      return;
    }
    setError(null);
    setEnhancing(true);
    try {
      const res = await apiFetch("/api/image/enhance", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ prompt: clean, style }),
      });
      const data = await res.json();
      if (!res.ok || !data?.enhancedPrompt) {
        setError(data?.error || "Could not enhance prompt right now.");
        return;
      }
      setPrompt(data.enhancedPrompt);
      onNotify?.("Prompt enhanced");
    } catch {
      setError("Could not reach the prompt enhancer. Try again.");
    } finally {
      setEnhancing(false);
    }
  };

  const handleDownload = () => {
    if (!currentImage) return;
    const ext = currentImage.mimeType.includes("png") ? "png" : "jpg";
    const slug = currentImage.prompt
      .toLowerCase()
      .replace(/[^a-z0-9]+/g, "-")
      .replace(/^-|-$/g, "")
      .slice(0, 36);
    const a = document.createElement("a");
    a.href = currentImage.imageUrl;
    a.download = `ankita-${slug || "image"}.${ext}`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    onNotify?.("Image downloaded");
  };

  const handleCopyPrompt = async () => {
    const text = currentImage?.promptUsed || prompt.trim();
    if (!text) return;
    try {
      await navigator.clipboard.writeText(text);
      setCopiedPrompt(true);
      window.setTimeout(() => setCopiedPrompt(false), 1500);
    } catch {
      // Ignore clipboard failures
    }
  };

  const handleCopyImage = async () => {
    if (!currentImage) return;
    try {
      const res = await fetch(currentImage.imageUrl);
      const blob = await res.blob();
      // Convert JPEG to PNG via canvas if browser clipboard requires PNG
      let pngBlob = blob;
      if (blob.type !== "image/png") {
        const bitmap = await createImageBitmap(blob);
        const canvas = document.createElement("canvas");
        canvas.width = bitmap.width;
        canvas.height = bitmap.height;
        const ctx = canvas.getContext("2d");
        if (ctx) {
          ctx.drawImage(bitmap, 0, 0);
          const converted = await new Promise<Blob | null>((resolve) =>
            canvas.toBlob(resolve, "image/png")
          );
          if (converted) pngBlob = converted;
        }
      }
      await navigator.clipboard.write([new ClipboardItem({ "image/png": pngBlob })]);
      setCopiedImg(true);
      onNotify?.("Image copied to clipboard");
      window.setTimeout(() => setCopiedImg(false), 1500);
    } catch {
      onNotify?.("Copy image not supported on this browser — use Download");
    }
  };

  const handleDeleteHistory = (id: string) => {
    setHistory((prev) => {
      const next = prev.filter((item) => item.id !== id);
      saveHistory(next);
      return next;
    });
    if (currentImage?.id === id) {
      setCurrentImage(null);
    }
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label="Image Generator"
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
      className="fixed inset-0 z-[65] flex items-center justify-center bg-black/70 p-3 backdrop-blur-sm sm:p-5"
    >
      <div className="relative flex max-h-[92vh] w-full max-w-4xl flex-col overflow-hidden rounded-3xl border border-[#DDE2E8] bg-white shadow-[0_32px_90px_-16px_rgba(34,211,238,0.35)] dark:border-[#1E2940] dark:bg-[#0B101B]">
        {/* Glowing cyan -> purple -> blue rim matching CustomizeModal */}
        <div className="h-[3px] w-full shrink-0 bg-gradient-to-r from-[#22D3EE] via-[#A855F7] to-[#3B82F6]" />

        {/* Header */}
        <div className="flex shrink-0 items-center justify-between border-b border-[#EDF0F4] px-5 py-3.5 dark:border-[#1E2940]">
          <div className="flex items-center gap-2.5">
            <div className="flex h-9 w-9 items-center justify-center rounded-xl bg-gradient-to-br from-[#22D3EE]/20 to-[#A855F7]/20 text-[#0891B2] dark:text-[#22D3EE]">
              <ImageIcon className="h-4 w-4" />
            </div>
            <div>
              <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Create Image
              </h2>
              <p className="text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                Free Flux & Anime studio with AI prompt enhancement
              </p>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close image generator"
            className="flex h-9 w-9 items-center justify-center rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] text-[#525C6E] transition-colors hover:text-[#141923] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {/* Body */}
        <div className="grid min-h-0 flex-1 grid-cols-1 gap-0 overflow-y-auto subtle-scroll md:grid-cols-[1.05fr_0.95fr]">
          {/* Controls Column */}
          <div className="flex flex-col gap-4 border-b border-[#EDF0F4] p-5 md:border-r md:border-b-0 dark:border-[#1E2940]">
            <div>
              <div className="mb-1.5 flex items-center justify-between">
                <label
                  htmlFor="ankita-image-prompt"
                  className="text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]"
                >
                  Prompt
                </label>
                <button
                  type="button"
                  onClick={handleEnhancePrompt}
                  disabled={enhancing || generating || !prompt.trim()}
                  className="inline-flex items-center gap-1 rounded-lg bg-[#A855F7]/10 px-2.5 py-1 text-[11px] font-medium text-[#7E22CE] transition-colors hover:bg-[#A855F7]/20 disabled:opacity-45 dark:bg-[#A855F7]/15 dark:text-[#C084FC]"
                >
                  {enhancing ? (
                    <Loader2 className="h-3 w-3 animate-spin" />
                  ) : (
                    <Wand2 className="h-3 w-3" />
                  )}
                  <span>{enhancing ? "Enhancing..." : "Enhance"}</span>
                </button>
              </div>
              <textarea
                id="ankita-image-prompt"
                rows={4}
                value={prompt}
                onChange={(e) => setPrompt(e.target.value)}
                onKeyDown={(e) => {
                  if ((e.metaKey || e.ctrlKey) && e.key === "Enter" && !generating) {
                    e.preventDefault();
                    void handleGenerate();
                  }
                }}
                placeholder="Describe what you want to see — subject, lighting, mood, camera angle..."
                maxLength={600}
                className="w-full resize-none rounded-2xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 py-3 text-sm leading-relaxed text-[#141923] placeholder:text-[#8690A2] focus:border-[#0891B2] focus:outline-none dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA] dark:placeholder:text-[#64748B] dark:focus:border-[#22D3EE]"
              />
              <div className="mt-2 flex flex-wrap gap-1.5">
                {QUICK_IDEAS.map((idea) => (
                  <button
                    key={idea}
                    type="button"
                    onClick={() => setPrompt(idea)}
                    className="max-w-full truncate rounded-lg border border-[#DDE2E8] bg-white px-2 py-1 text-[11px] text-[#525C6E] transition-colors hover:border-[#0891B2]/50 hover:text-[#141923] dark:border-[#1E2940] dark:bg-[#121A2B]/60 dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                  >
                    {idea.slice(0, 34)}…
                  </button>
                ))}
              </div>
            </div>

            {/* Style Preset */}
            <div>
              <p className="mb-1.5 text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                Style
              </p>
              <div className="flex flex-wrap gap-1.5">
                {STYLE_PRESETS.map((preset) => {
                  const active = style === preset.id;
                  return (
                    <button
                      key={preset.id}
                      type="button"
                      onClick={() => setStyle(preset.id)}
                      className={`rounded-xl border px-2.5 py-1.5 text-xs font-medium transition-colors ${
                        active
                          ? "border-[#0891B2] bg-[#E6F2F4] text-[#0891B2] dark:border-[#22D3EE] dark:bg-[#22D3EE]/15 dark:text-[#22D3EE]"
                          : "border-[#DDE2E8] bg-[#F6F7F9] text-[#525C6E] hover:border-[#0891B2]/40 dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#94A3B8]"
                      }`}
                    >
                      {preset.label}
                    </button>
                  );
                })}
              </div>
            </div>

            {/* Aspect Ratio & Model */}
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div>
                <p className="mb-1.5 text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Aspect Ratio
                </p>
                <div className="grid grid-cols-5 gap-1">
                  {ASPECT_RATIOS.map((ar) => {
                    const active = aspectRatio === ar.id;
                    return (
                      <button
                        key={ar.id}
                        type="button"
                        title={ar.hint}
                        onClick={() => setAspectRatio(ar.id)}
                        className={`rounded-xl border py-1.5 text-[11px] font-semibold transition-colors ${
                          active
                            ? "border-[#0891B2] bg-[#E6F2F4] text-[#0891B2] dark:border-[#22D3EE] dark:bg-[#22D3EE]/15 dark:text-[#22D3EE]"
                            : "border-[#DDE2E8] bg-[#F6F7F9] text-[#525C6E] hover:border-[#0891B2]/40 dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#94A3B8]"
                        }`}
                      >
                        {ar.label}
                      </button>
                    );
                  })}
                </div>
              </div>

              <div>
                <p className="mb-1.5 text-xs font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Model
                </p>
                <div className="grid grid-cols-3 gap-1">
                  {MODEL_OPTIONS.map((m) => {
                    const active = model === m.id;
                    return (
                      <button
                        key={m.id}
                        type="button"
                        title={m.hint}
                        onClick={() => setModel(m.id)}
                        className={`rounded-xl border px-1.5 py-1.5 text-[11px] font-semibold transition-colors ${
                          active
                            ? "border-[#A855F7] bg-[#A855F7]/15 text-[#7E22CE] dark:border-[#C084FC] dark:text-[#C084FC]"
                            : "border-[#DDE2E8] bg-[#F6F7F9] text-[#525C6E] hover:border-[#A855F7]/40 dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#94A3B8]"
                        }`}
                      >
                        {m.label}
                      </button>
                    );
                  })}
                </div>
              </div>
            </div>

            {error && (
              <div className="rounded-xl border border-rose-500/35 bg-rose-500/10 px-3.5 py-2.5 text-xs text-rose-700 dark:text-rose-300">
                {error}
              </div>
            )}

            {/* Primary Generate Bar */}
            <div className="mt-auto flex items-center gap-2 pt-1">
              <button
                type="button"
                onClick={() => void handleGenerate()}
                disabled={generating || !prompt.trim()}
                className="inline-flex min-h-[44px] flex-1 items-center justify-center gap-2 rounded-2xl bg-gradient-to-r from-[#0891B2] via-[#7C3AED] to-[#2563EB] px-4 text-sm font-semibold text-white shadow-lg shadow-[#0891B2]/20 transition-opacity hover:opacity-95 disabled:opacity-45"
              >
                {generating ? (
                  <>
                    <Loader2 className="h-4 w-4 animate-spin" />
                    <span>Generating…</span>
                  </>
                ) : (
                  <>
                    <Sparkles className="h-4 w-4" />
                    <span>Generate Image</span>
                  </>
                )}
              </button>
              <button
                type="button"
                disabled={generating || !prompt.trim()}
                onClick={() => void handleGenerate(Math.floor(Math.random() * 99999999))}
                title="New random variation"
                aria-label="Generate random variation"
                className="flex h-[44px] w-[44px] shrink-0 items-center justify-center rounded-2xl border border-[#DDE2E8] bg-[#F6F7F9] text-[#525C6E] transition-colors hover:border-[#0891B2]/50 hover:text-[#141923] disabled:opacity-40 dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
              >
                <Dices className="h-4 w-4" />
              </button>
            </div>
          </div>

          {/* Preview Column */}
          <div className="flex flex-col gap-3 bg-[#F6F7F9]/60 p-5 dark:bg-[#05070D]/60">
            <div className="relative flex min-h-[260px] flex-1 items-center justify-center overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white dark:border-[#1E2940] dark:bg-[#0B101B]">
              {generating ? (
                <div className="flex flex-col items-center gap-3 p-6 text-center">
                  <div className="flex h-12 w-12 items-center justify-center rounded-2xl bg-gradient-to-br from-[#22D3EE]/20 to-[#A855F7]/20">
                    <Loader2 className="h-6 w-6 animate-spin text-[#0891B2] dark:text-[#22D3EE]" />
                  </div>
                  <div>
                    <p className="text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                      Painting your image…
                    </p>
                    <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#94A3B8]">
                      Model: {model} · {aspectRatio}
                    </p>
                  </div>
                </div>
              ) : currentImage ? (
                <img
                  src={currentImage.imageUrl}
                  alt={currentImage.prompt}
                  referrerPolicy="no-referrer"
                  className="max-h-[380px] w-full object-contain"
                />
              ) : (
                <div className="flex flex-col items-center gap-2.5 p-6 text-center">
                  <div className="flex h-12 w-12 items-center justify-center rounded-2xl border border-[#DDE2E8] bg-[#F6F7F9] text-[#8690A2] dark:border-[#1E2940] dark:bg-[#121A2B] dark:text-[#64748B]">
                    <ImageIcon className="h-5 w-5" />
                  </div>
                  <p className="text-sm font-medium text-[#141923] dark:text-[#EDF2FA]">
                    Your image preview appears here
                  </p>
                  <p className="max-w-[220px] text-xs text-[#525C6E] dark:text-[#94A3B8]">
                    Pick a style and ratio, then press Generate (or Ctrl+Enter).
                  </p>
                </div>
              )}
            </div>

            {currentImage && (
              <div className="flex flex-wrap items-center gap-1.5">
                <button
                  type="button"
                  onClick={handleDownload}
                  className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3 text-xs font-medium text-[#141923] transition-colors hover:border-[#0891B2] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
                >
                  <Download className="h-3.5 w-3.5" />
                  <span>Download</span>
                </button>
                <button
                  type="button"
                  onClick={() => void handleCopyImage()}
                  className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3 text-xs font-medium text-[#141923] transition-colors hover:border-[#0891B2] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA]"
                >
                  {copiedImg ? (
                    <Check className="h-3.5 w-3.5 text-emerald-500" />
                  ) : (
                    <Copy className="h-3.5 w-3.5" />
                  )}
                  <span>{copiedImg ? "Copied" : "Copy"}</span>
                </button>
                <button
                  type="button"
                  onClick={() => void handleCopyPrompt()}
                  title="Copy full styled prompt"
                  className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-2.5 text-xs font-medium text-[#525C6E] transition-colors hover:text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                >
                  {copiedPrompt ? (
                    <Check className="h-3.5 w-3.5 text-emerald-500" />
                  ) : (
                    <Copy className="h-3.5 w-3.5" />
                  )}
                  <span>{copiedPrompt ? "Prompt Copied" : "Copy Prompt"}</span>
                </button>
                <button
                  type="button"
                  onClick={() => void handleGenerate(seed)}
                  title="Regenerate with same seed"
                  className="inline-flex min-h-[36px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-2.5 text-xs font-medium text-[#525C6E] transition-colors hover:text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                >
                  <RefreshCw className="h-3.5 w-3.5" />
                </button>
                {onSendToChat && (
                  <button
                    type="button"
                    onClick={() => {
                      onSendToChat(currentImage);
                      onClose();
                    }}
                    className="ml-auto inline-flex min-h-[36px] items-center gap-1.5 rounded-xl bg-[#0891B2] px-3 text-xs font-semibold text-white transition-opacity hover:opacity-90 dark:bg-[#22D3EE] dark:text-[#05070D]"
                  >
                    <Send className="h-3.5 w-3.5" />
                    <span>Send to Chat</span>
                  </button>
                )}
              </div>
            )}

            {/* Recent History Strip */}
            {history.length > 0 && (
              <div className="pt-1">
                <div className="mb-1.5 flex items-center justify-between">
                  <span className="inline-flex items-center gap-1 text-[11px] font-semibold text-[#525C6E] dark:text-[#94A3B8]">
                    <History className="h-3 w-3" />
                    Recent
                  </span>
                  <span className="text-[10px] text-[#8690A2] dark:text-[#64748B]">
                    {history.length} saved
                  </span>
                </div>
                <div className="flex gap-2 overflow-x-auto pb-1 subtle-scroll">
                  {history.map((item) => {
                    const selected = currentImage?.id === item.id;
                    return (
                      <div key={item.id} className="group relative shrink-0">
                        <button
                          type="button"
                          onClick={() => {
                            setCurrentImage(item);
                            setPrompt(item.prompt);
                            setStyle(item.style);
                            setAspectRatio(item.aspectRatio);
                            setModel(item.model);
                            setSeed(item.seed);
                          }}
                          title={item.prompt}
                          className={`block h-14 w-14 overflow-hidden rounded-xl border-2 transition-transform hover:scale-[1.03] ${
                            selected
                              ? "border-[#22D3EE]"
                              : "border-[#DDE2E8] dark:border-[#1E2940]"
                          }`}
                        >
                          <img
                            src={item.imageUrl}
                            alt={item.prompt}
                            referrerPolicy="no-referrer"
                            className="h-full w-full object-cover"
                          />
                        </button>
                        <button
                          type="button"
                          onClick={() => handleDeleteHistory(item.id)}
                          aria-label="Remove image from history"
                          className="absolute -top-1 -right-1 hidden h-4 w-4 items-center justify-center rounded-full bg-rose-600 text-white group-hover:flex"
                        >
                          <Trash2 className="h-2.5 w-2.5" />
                        </button>
                      </div>
                    );
                  })}
                </div>
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
