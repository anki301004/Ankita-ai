import React, { useEffect, useRef, useState } from "react";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import {
  ArrowUp,
  AtSign,
  BookmarkPlus,
  Brain,
  Briefcase,
  CalendarPlus,
  Check,
  Code2,
  Copy,
  Download,
  ExternalLink,
  FileAudio,
  FileText,
  Gem,
  Globe,
  GraduationCap,
  HeartPulse,
  History,
  Image as ImageIcon,
  ImagePlus,
  Layers,
  Loader2,
  Mic,
  MicOff,
  Paperclip,
  Pencil,
  PenTool,
  Phone,
  RotateCcw,
  Search,
  SlidersHorizontal,
  Sparkles,
  Square,
  Trash2,
  Users,
  Volume2,
  Wallet,
  Wand2,
  X,
} from "lucide-react";
import { apiFetch } from "../lib/api";
import { AnkitaOrb } from "./AnkitaOrb";
import { PipelineTraceBar } from "./PipelineTraceBar";
import { AI_AGENTS, getAgentById, suggestAgentForMessage } from "../lib/agents";
import { filterExtensions } from "../lib/extensions";
import { extractOptionalNextPrompt, parseNextPrompt } from "../lib/nextPrompt";
import { CURATED_VOICE_OPTIONS, DEFAULT_VOICE_ID } from "../lib/voiceCommands";
import {
  MODE_META,
  type AgentId,
  type ChatAttachment,
  type ChatMessage,
  type ResponseStyle,
  type StudentProfile,
  type StudyMode,
  type ThinkingDepth,
} from "../types";

interface SpeechRecognitionAlternativeLike {
  transcript: string;
}

interface SpeechRecognitionResultLike {
  0: SpeechRecognitionAlternativeLike;
  isFinal: boolean;
}

interface SpeechRecognitionEventLike {
  results: ArrayLike<SpeechRecognitionResultLike>;
}

interface SpeechRecognitionLike {
  lang: string;
  interimResults: boolean;
  maxAlternatives: number;
  start: () => void;
  stop: () => void;
  onresult: ((ev: SpeechRecognitionEventLike) => void) | null;
  onerror: (() => void) | null;
  onend: (() => void) | null;
}

interface ChatViewProps {
  messages: ChatMessage[];
  activeAgent: AgentId;
  onAgentChange: (agentId: AgentId) => void;
  activeMode: StudyMode;
  onModeChange: (mode: StudyMode) => void;
  onSend: (
    text: string,
    attachment?: ChatAttachment
  ) => void;
  onStopStreaming: () => void;
  isStreaming: boolean;
  streamingStatus?: string | null;
  speakingId: string | null;
  onSpeak: (id: string, text: string) => void;
  onStopSpeak: () => void;
  onCreateFlashcards: (message: ChatMessage) => Promise<void>;
  onExtractTimetable: (message: ChatMessage) => Promise<void>;
  onTrackWeakFromMessage: (message: ChatMessage) => void;
  profile: StudentProfile;
  lowDataMode: boolean;
  liveWebSearch: boolean;
  onToggleLiveWeb: () => void;
  autoSwitchAgent: boolean;
  onToggleAutoSwitch: () => void;
  thinkingDepth?: ThinkingDepth;
  onThinkingDepthChange?: (depth: ThinkingDepth) => void;
  responseStyle?: ResponseStyle;
  onResponseStyleChange?: (style: ResponseStyle) => void;
  neuralTtsEnabled?: boolean;
  onToggleNeuralTts?: () => void;
  voiceName?: string;
  onVoiceNameChange?: (voice: string) => void;
  onRegenerateLast?: () => void;
  onEditResendMessage?: (messageId: string, newText: string) => void;
  onExportChatMarkdown?: () => void;
  busyActionId: string | null;
  onOpenVoice: () => void;
  onOpenHistory?: () => void;
  onOpenCustomize?: () => void;
  onOpenImageGen?: () => void;
  openDocsSignal?: number;
  activeGemName?: string | null;
  onDeleteMessage?: (id: string) => void;
  onSaveMessageToMemory?: (text: string) => void;
  showPipelineTrace?: boolean;
}

const AGENT_ICONS: Record<AgentId, React.ComponentType<{ className?: string }>> = {
  general: Sparkles,
  team: Users,
  tutor: GraduationCap,
  coder: Code2,
  business: Briefcase,
  writer: PenTool,
  finance: Wallet,
  researcher: Search,
  wellness: HeartPulse,
};

const QUICK_COMMANDS = [
  "timer 25",
  "open ncert",
  "open diksha",
  "calc 15% of 480",
  "note Revise formulas",
  "weak Trigonometry",
  "help",
];

function formatTime(ts: number): string {
  try {
    return new Date(ts).toLocaleTimeString([], {
      hour: "2-digit",
      minute: "2-digit",
    });
  } catch {
    return "";
  }
}

async function compressImageForMobile(
  file: File
): Promise<{ mimeType: string; data: string; previewUrl: string }> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const img = new Image();
      img.onload = () => {
        const maxDim = 1024;
        let { width, height } = img;
        if (width > maxDim || height > maxDim) {
          if (width > height) {
            height = Math.round((height * maxDim) / width);
            width = maxDim;
          } else {
            width = Math.round((width * maxDim) / height);
            height = maxDim;
          }
        }
        const canvas = document.createElement("canvas");
        canvas.width = width;
        canvas.height = height;
        const ctx = canvas.getContext("2d");
        if (!ctx) {
          reject(new Error("Could not process image"));
          return;
        }
        ctx.drawImage(img, 0, 0, width, height);
        const dataUrl = canvas.toDataURL("image/jpeg", 0.78);
        const base64 = dataUrl.split(",")[1] || "";
        resolve({
          mimeType: "image/jpeg",
          data: base64,
          previewUrl: dataUrl,
        });
      };
      img.onerror = () => reject(new Error("Could not read image"));
      img.src = typeof reader.result === "string" ? reader.result : "";
    };
    reader.onerror = () => reject(new Error("File read failed"));
    reader.readAsDataURL(file);
  });
}

const CHAT_VOICE_OPTIONS: Array<{ id: string; label: string }> =
  CURATED_VOICE_OPTIONS.map(({ id, label }) => ({ id, label }));

async function fileToBase64(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const result = typeof reader.result === "string" ? reader.result : "";
      resolve(result.split(",")[1] || "");
    };
    reader.onerror = () => reject(new Error("File read failed"));
    reader.readAsDataURL(file);
  });
}

function blobToBase64(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const result = typeof reader.result === "string" ? reader.result : "";
      resolve(result.split(",")[1] || "");
    };
    reader.onerror = () => reject(new Error("Audio read failed"));
    reader.readAsDataURL(blob);
  });
}

export function ChatView({
  messages,
  activeAgent,
  onAgentChange,
  activeMode,
  onModeChange,
  onSend,
  onStopStreaming,
  isStreaming,
  streamingStatus,
  speakingId,
  onSpeak,
  onStopSpeak,
  onCreateFlashcards,
  onExtractTimetable,
  onTrackWeakFromMessage,
  profile,
  lowDataMode,
  liveWebSearch,
  onToggleLiveWeb,
  autoSwitchAgent,
  onToggleAutoSwitch,
  thinkingDepth = "auto",
  onThinkingDepthChange,
  responseStyle = "balanced",
  onResponseStyleChange,
  neuralTtsEnabled = true,
  onToggleNeuralTts,
  voiceName = DEFAULT_VOICE_ID,
  onVoiceNameChange,
  onRegenerateLast,
  onEditResendMessage,
  onExportChatMarkdown,
  busyActionId,
  onOpenVoice,
  onOpenHistory,
  onOpenCustomize,
  onOpenImageGen,
  openDocsSignal = 0,
  activeGemName,
  onDeleteMessage,
  onSaveMessageToMemory,
}: ChatViewProps) {
  const [input, setInput] = useState("");
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [pendingAttachment, setPendingAttachment] = useState<ChatAttachment | null>(null);
  const [isListening, setIsListening] = useState(false);
  const [isTranscribing, setIsTranscribing] = useState(false);
  const [recordSeconds, setRecordSeconds] = useState(0);
  const [voiceError, setVoiceError] = useState<string | null>(null);
  const [composerPulse, setComposerPulse] = useState(false);
  const [pastedPromptMsgId, setPastedPromptMsgId] = useState<string | null>(null);
  const [controlsOpen, setControlsOpen] = useState(false);
  const [isDragging, setIsDragging] = useState(false);
  const [editingUserMsgId, setEditingUserMsgId] = useState<string | null>(null);
  const [editingUserText, setEditingUserText] = useState("");
  const [voiceOptions, setVoiceOptions] = useState(CHAT_VOICE_OPTIONS);
  const extensionSuggestions = filterExtensions(input);

  const bottomRef = useRef<HTMLDivElement>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const lastDocsSignalRef = useRef(0);

  useEffect(() => {
    let active = true;
    void apiFetch("/api/voices")
      .then((r) => (r.ok ? r.json() : null))
      .then((data: { voices?: Array<{ id: string; label: string }> } | null) => {
        if (active && data?.voices && data.voices.length > 0) {
          setVoiceOptions(data.voices);
        }
      })
      .catch(() => undefined);
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    if (openDocsSignal > 0 && openDocsSignal !== lastDocsSignalRef.current) {
      lastDocsSignalRef.current = openDocsSignal;
      window.setTimeout(() => fileInputRef.current?.click(), 120);
    }
  }, [openDocsSignal]);
  const textareaRef = useRef<HTMLTextAreaElement>(null);
  const recognitionRef = useRef<SpeechRecognitionLike | null>(null);
  const mediaRecorderRef = useRef<MediaRecorder | null>(null);
  const recordChunksRef = useRef<Blob[]>([]);
  const recordTimerRef = useRef<number | null>(null);
  const recordStreamRef = useRef<MediaStream | null>(null);
  const pulseTimerRef = useRef<number | null>(null);

  const loadPromptIntoComposer = (promptText: string, msgId?: string) => {
    setInput(promptText);
    const el = textareaRef.current;
    if (el) {
      // Update DOM value & focus synchronously inside the tap gesture so mobile keyboards open
      el.value = promptText;
      el.focus();
      el.style.height = "auto";
      el.style.height = `${Math.min(el.scrollHeight, 120)}px`;
      el.setSelectionRange(promptText.length, promptText.length);
      window.requestAnimationFrame(() => {
        el.style.height = "auto";
        el.style.height = `${Math.min(el.scrollHeight, 120)}px`;
        el.setSelectionRange(promptText.length, promptText.length);
      });
    }
    setComposerPulse(true);
    if (msgId) setPastedPromptMsgId(msgId);
    if (pulseTimerRef.current) window.clearTimeout(pulseTimerRef.current);
    pulseTimerRef.current = window.setTimeout(() => {
      setComposerPulse(false);
      setPastedPromptMsgId(null);
    }, 1500);
  };

  const showWelcomeStarters = messages.length <= 1;
  const activeAgentInfo = getAgentById(activeAgent);
  const visibleModes =
    activeAgent === "tutor"
      ? MODE_META
      : MODE_META.filter(
          (m) =>
            m.id === "chat" ||
            m.id === "plan" ||
            m.id === "write" ||
            m.id === "agent"
        );
  const activeModeInfo =
    MODE_META.find((m) => m.id === activeMode) ?? MODE_META[0];

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: "smooth", block: "end" });
  }, [messages.length, isStreaming]);

  useEffect(() => {
    return () => {
      recognitionRef.current?.stop();
      if (mediaRecorderRef.current && mediaRecorderRef.current.state !== "inactive") {
        mediaRecorderRef.current.stop();
      }
      if (recordStreamRef.current) {
        recordStreamRef.current.getTracks().forEach((t) => t.stop());
      }
      if (recordTimerRef.current) window.clearInterval(recordTimerRef.current);
      if (pulseTimerRef.current) window.clearTimeout(pulseTimerRef.current);
    };
  }, []);

  const handleSubmit = (e?: React.FormEvent) => {
    e?.preventDefault();
    if (isStreaming) return;
    const trimmed = input.trim();
    if (!trimmed && !pendingAttachment) return;
    onSend(trimmed, pendingAttachment ?? undefined);
    setInput("");
    setPendingAttachment(null);
    setVoiceError(null);
    if (textareaRef.current) {
      textareaRef.current.style.height = "auto";
    }
  };

  const handleKeyDown = (e: React.KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === "Enter" && !e.shiftKey) {
      e.preventDefault();
      handleSubmit();
    }
  };

  const handleCopy = async (id: string, text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      setCopiedId(id);
      window.setTimeout(() => setCopiedId(null), 1800);
    } catch {
      // Fallback ignored if clipboard blocked
    }
  };

  const attachFile = async (file: File) => {
    setVoiceError(null);
    const maxBytes = 4 * 1024 * 1024;
    if (file.size > maxBytes) {
      setVoiceError("Please pick a file smaller than 4 MB.");
      return;
    }

    try {
      if (file.type.startsWith("image/")) {
        const compressed = await compressImageForMobile(file);
        setPendingAttachment({
          kind: "image",
          mimeType: compressed.mimeType,
          data: compressed.data,
          previewUrl: compressed.previewUrl,
          fileName: file.name,
        });
        return;
      }

      if (file.type.startsWith("audio/")) {
        const base64 = await fileToBase64(file);
        setPendingAttachment({
          kind: "audio",
          mimeType: file.type.split(";")[0] || "audio/webm",
          data: base64,
          fileName: file.name,
        });
        return;
      }

      const isPdf = file.type === "application/pdf" || file.name.toLowerCase().endsWith(".pdf");
      const isTextLike =
        file.type.startsWith("text/") ||
        /\.(txt|md|csv|json|js|ts|tsx|jsx|py|html|css|xml|yaml|yml)$/i.test(file.name);

      if (isPdf) {
        const base64 = await fileToBase64(file);
        setPendingAttachment({
          kind: "document",
          mimeType: "application/pdf",
          data: base64,
          fileName: file.name,
        });
        return;
      }

      if (isTextLike) {
        const rawText = await file.text();
        const clipped = rawText.slice(0, 60000);
        const bytes = new TextEncoder().encode(clipped);
        let binary = "";
        for (let i = 0; i < bytes.length; i += 1) {
          binary += String.fromCharCode(bytes[i]);
        }
        setPendingAttachment({
          kind: "document",
          mimeType: "text/plain",
          data: window.btoa(binary),
          fileName: file.name,
        });
        return;
      }

      setVoiceError("Supported files: Images, PDF, Audio, TXT, MD, CSV, JSON, or Code.");
    } catch {
      setVoiceError("Could not read that file. Please try another.");
    }
  };

  const handleFileChange = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = "";
    if (!file) return;
    await attachFile(file);
  };

  const handleComposerPaste = (e: React.ClipboardEvent<HTMLTextAreaElement>) => {
    const items = e.clipboardData?.items;
    if (!items) return;
    for (let i = 0; i < items.length; i += 1) {
      const item = items[i];
      if (item.kind === "file") {
        const file = item.getAsFile();
        if (file && file.type.startsWith("image/")) {
          e.preventDefault();
          void attachFile(file);
          return;
        }
      }
    }
  };

  const stopRecordingAndTranscribe = () => {
    if (recordTimerRef.current) {
      window.clearInterval(recordTimerRef.current);
      recordTimerRef.current = null;
    }
    const recorder = mediaRecorderRef.current;
    if (recorder && recorder.state !== "inactive") {
      recorder.stop();
    } else if (recognitionRef.current) {
      recognitionRef.current.stop();
      setIsListening(false);
    } else {
      setIsListening(false);
    }
  };

  const toggleVoice = async () => {
    setVoiceError(null);
    if (isTranscribing) return;
    if (isListening) {
      stopRecordingAndTranscribe();
      return;
    }

    // Prefer studio-grade MediaRecorder + Gemini 3.5 Transcribe (Hindi/Hinglish/English)
    if (typeof MediaRecorder !== "undefined" && navigator.mediaDevices?.getUserMedia) {
      try {
        const stream = await navigator.mediaDevices.getUserMedia({
          audio: { echoCancellation: true, noiseSuppression: true },
        });
        recordStreamRef.current = stream;
        const preferredMime = MediaRecorder.isTypeSupported("audio/webm;codecs=opus")
          ? "audio/webm;codecs=opus"
          : MediaRecorder.isTypeSupported("audio/webm")
          ? "audio/webm"
          : MediaRecorder.isTypeSupported("audio/mp4")
          ? "audio/mp4"
          : "";
        const recorder = preferredMime
          ? new MediaRecorder(stream, { mimeType: preferredMime })
          : new MediaRecorder(stream);
        recordChunksRef.current = [];

        recorder.ondataavailable = (ev) => {
          if (ev.data.size > 0) recordChunksRef.current.push(ev.data);
        };
        recorder.onstop = () => {
          stream.getTracks().forEach((t) => t.stop());
          recordStreamRef.current = null;
          setIsListening(false);
          setRecordSeconds(0);
          const blob = new Blob(recordChunksRef.current, {
            type: preferredMime || recorder.mimeType || "audio/webm",
          });
          if (blob.size < 400) return;

          setIsTranscribing(true);
          void (async () => {
            try {
              const audioBase64 = await blobToBase64(blob);
              const res = await apiFetch("/api/transcribe", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                  audioBase64,
                  mimeType: (blob.type || "audio/webm").split(";")[0],
                }),
              });
              const data = (await res.json()) as { text?: string; error?: string };
              if (!res.ok) throw new Error(data.error || "Transcription failed.");
              const transcript = data.text?.trim();
              if (transcript) {
                setInput((prev) => {
                  const next = prev ? `${prev} ${transcript}` : transcript;
                  window.requestAnimationFrame(() => {
                    const el = textareaRef.current;
                    if (!el) return;
                    el.focus();
                    el.style.height = "auto";
                    el.style.height = `${Math.min(el.scrollHeight, 120)}px`;
                    el.setSelectionRange(next.length, next.length);
                  });
                  return next;
                });
              } else {
                setVoiceError("Didn't catch clear speech. Try speaking a bit closer.");
              }
            } catch (err) {
              setVoiceError(
                err instanceof Error ? err.message : "Could not transcribe voice note."
              );
            } finally {
              setIsTranscribing(false);
            }
          })();
        };

        mediaRecorderRef.current = recorder;
        setRecordSeconds(0);
        setIsListening(true);
        recorder.start();
        recordTimerRef.current = window.setInterval(() => {
          setRecordSeconds((s) => {
            if (s >= 59) {
              stopRecordingAndTranscribe();
              return 60;
            }
            return s + 1;
          });
        }, 1000);
        return;
      } catch {
        // Fall through to browser SpeechRecognition if MediaRecorder fails
      }
    }

    const win = window as unknown as {
      SpeechRecognition?: new () => SpeechRecognitionLike;
      webkitSpeechRecognition?: new () => SpeechRecognitionLike;
    };
    const RecognitionCtor =
      win.SpeechRecognition || win.webkitSpeechRecognition;

    if (!RecognitionCtor) {
      setVoiceError("Microphone voice input is not supported in this browser.");
      return;
    }

    const recognition = new RecognitionCtor();
    recognition.lang = profile.language === "hindi" ? "hi-IN" : "en-IN";
    recognition.interimResults = false;
    recognition.maxAlternatives = 1;

    recognition.onresult = (event) => {
      const lastIndex = event.results.length - 1;
      const transcript = event.results[lastIndex]?.[0]?.transcript || "";
      if (transcript) {
        setInput((prev) => (prev ? `${prev} ${transcript}` : transcript));
      }
    };
    recognition.onerror = () => {
      setIsListening(false);
      setVoiceError("Microphone access denied or unclear audio.");
    };
    recognition.onend = () => {
      setIsListening(false);
    };

    recognitionRef.current = recognition;
    setIsListening(true);
    recognition.start();
  };

  const showingSlashMenu = input.trim().startsWith("/");
  const showingMentionMenu = input.trim().startsWith("@") && !input.trim().includes(" ");
  const liveRecommendation =
    !showingSlashMenu && !showingMentionMenu ? suggestAgentForMessage(input) : null;
  const recommendedAgentInfo =
    liveRecommendation && liveRecommendation.agentId !== activeAgent
      ? getAgentById(liveRecommendation.agentId)
      : null;

  return (
    <div className="flex h-full min-h-0 flex-col bg-[#F6F7F9] dark:bg-[#0D1117]">
      {/* Multi-Agent Switcher + Mode Toolbar */}
      <div className="shrink-0 border-b border-[#DDE2E8] bg-white px-3 py-2.5 dark:border-[#283140] dark:bg-[#151B23] sm:px-6">
        <div className="mx-auto space-y-2 max-w-4xl">
          <div className="flex items-center justify-between gap-2">
            <div className="flex min-w-0 flex-1 items-center gap-1.5 overflow-x-auto pb-0.5 subtle-scroll">
              {AI_AGENTS.map((agent) => {
                const Icon = AGENT_ICONS[agent.id];
                const active = activeAgent === agent.id;
                return (
                  <button
                    key={agent.id}
                    type="button"
                    onClick={() => onAgentChange(agent.id)}
                    title={agent.tagline}
                    className={`inline-flex min-h-[36px] shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 py-1.5 text-xs font-medium transition-colors ${
                      active
                        ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                        : "border border-[#DDE2E8] bg-[#F6F7F9] text-[#525C6E] hover:border-[#0F5C6E]/50 hover:text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
                    }`}
                  >
                    <Icon className="h-3.5 w-3.5 shrink-0" />
                    <span>{agent.shortLabel}</span>
                  </button>
                );
              })}
            </div>
            <div className="flex shrink-0 items-center gap-1.5">
              <button
                type="button"
                onClick={onToggleAutoSwitch}
                aria-pressed={autoSwitchAgent}
                title={
                  autoSwitchAgent
                    ? "Auto-switch specialists based on your question is ON"
                    : "Turn on automatic specialist switching"
                }
                className={`inline-flex min-h-[36px] shrink-0 items-center gap-1 whitespace-nowrap rounded-xl border px-2.5 py-1.5 text-xs font-medium transition-colors ${
                  autoSwitchAgent
                    ? "border-[#0F5C6E]/40 bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#38A3B8]/50 dark:bg-[#132C34] dark:text-[#38A3B8]"
                    : "border-[#DDE2E8] bg-white text-[#525C6E] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4]"
                }`}
              >
                <Wand2 className="h-3.5 w-3.5" />
                <span>Auto</span>
              </button>
              <button
                type="button"
                onClick={onToggleLiveWeb}
                aria-pressed={liveWebSearch}
                title={
                  liveWebSearch
                    ? "Live Google Search & URL reading is ON"
                    : "Turn on live web search & URL reading"
                }
                className={`inline-flex min-h-[36px] shrink-0 items-center gap-1.5 whitespace-nowrap rounded-xl border px-2.5 py-1.5 text-xs font-medium transition-colors ${
                  liveWebSearch
                    ? "border-[#0F5C6E]/40 bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#38A3B8]/50 dark:bg-[#132C34] dark:text-[#38A3B8]"
                    : "border-[#DDE2E8] bg-white text-[#525C6E] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4]"
                }`}
              >
                <Globe className="h-3.5 w-3.5" />
                <span className="hidden sm:inline">Live Web</span>
                <span className="sm:hidden">Web</span>
              </button>
              <button
                type="button"
                onClick={() => {
                  const trimmed = input.trim();
                  if (trimmed && !trimmed.startsWith("@")) {
                    void onSend(`@Research ${trimmed}`);
                    setInput("");
                  } else {
                    loadPromptIntoComposer("@Research ");
                  }
                }}
                title="Deep Research with live web citations right in Chat"
                aria-label="Run Deep Research in Chat"
                className="inline-flex min-h-[36px] shrink-0 items-center gap-1.5 whitespace-nowrap rounded-xl border border-[#DDE2E8] bg-white px-2.5 py-1.5 text-xs font-medium text-[#525C6E] transition-colors hover:border-[#0891B2]/50 hover:text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              >
                <Search className="h-3.5 w-3.5" />
                <span className="hidden sm:inline">Research</span>
              </button>
              {onOpenImageGen && (
                <button
                  type="button"
                  onClick={onOpenImageGen}
                  title="Generate AI image"
                  aria-label="Open image generator"
                  className="inline-flex min-h-[36px] shrink-0 items-center gap-1.5 whitespace-nowrap rounded-xl border border-[#DDE2E8] bg-white px-2.5 py-1.5 text-xs font-medium text-[#525C6E] transition-colors hover:border-[#0891B2]/50 hover:text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
                >
                  <ImageIcon className="h-3.5 w-3.5" />
                  <span className="hidden sm:inline">Image</span>
                </button>
              )}
              {onOpenCustomize && (
                <button
                  type="button"
                  onClick={onOpenCustomize}
                  title="Customize Ankita (Custom Gems, tone & instructions)"
                  aria-label="Customize Ankita AI"
                  className={`inline-flex min-h-[36px] shrink-0 items-center gap-1.5 whitespace-nowrap rounded-xl border px-2.5 py-1.5 text-xs font-medium transition-colors ${
                    activeGemName
                      ? "border-[#A855F7]/50 bg-[#A855F7]/10 text-[#7E22CE] dark:border-[#A855F7]/60 dark:bg-[#A855F7]/15 dark:text-[#C084FC]"
                      : "border-[#DDE2E8] bg-white text-[#525C6E] hover:border-[#0F5C6E]/50 hover:text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
                  }`}
                >
                  <Gem className="h-3.5 w-3.5" />
                  <span className="max-w-[96px] truncate hidden sm:inline">
                    {activeGemName || "Customize"}
                  </span>
                </button>
              )}
              {onOpenHistory && (
                <button
                  type="button"
                  onClick={onOpenHistory}
                  title="Manage chat history, saved memories & backups"
                  aria-label="Open chat history and saved memories"
                  className="inline-flex min-h-[36px] shrink-0 items-center gap-1.5 whitespace-nowrap rounded-xl border border-[#DDE2E8] bg-white px-2.5 py-1.5 text-xs font-medium text-[#525C6E] transition-colors hover:border-[#0F5C6E]/50 hover:text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
                >
                  <History className="h-3.5 w-3.5" />
                  <span className="hidden sm:inline">History</span>
                </button>
              )}
              <button
                type="button"
                onClick={() => setControlsOpen((v) => !v)}
                aria-expanded={controlsOpen}
                title="Advanced AI chat settings (thinking depth, style, neural voice)"
                aria-label="Toggle advanced chat controls"
                className={`inline-flex min-h-[36px] shrink-0 items-center gap-1 whitespace-nowrap rounded-xl border px-2.5 py-1.5 text-xs font-medium transition-colors ${
                  controlsOpen || thinkingDepth !== "auto" || responseStyle !== "balanced"
                    ? "border-[#0F5C6E]/40 bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#38A3B8]/50 dark:bg-[#132C34] dark:text-[#38A3B8]"
                    : "border-[#DDE2E8] bg-white text-[#525C6E] hover:border-[#0F5C6E]/50 hover:text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
                }`}
              >
                <SlidersHorizontal className="h-3.5 w-3.5" />
                <span className="hidden md:inline">Tune</span>
              </button>
              <button
                type="button"
                onClick={onOpenVoice}
                className="inline-flex min-h-[36px] shrink-0 items-center gap-1.5 whitespace-nowrap rounded-xl border border-[#0F5C6E] bg-[#E6F2F4] px-3 py-1.5 text-xs font-semibold text-[#0F5C6E] transition-colors hover:bg-[#D5E9ED] dark:border-[#38A3B8] dark:bg-[#132C34] dark:text-[#38A3B8] dark:hover:bg-[#1B3D47]"
              >
                <Phone className="h-3.5 w-3.5" />
                <span>Talk Live</span>
              </button>
            </div>
          </div>

          {controlsOpen && (
            <div className="flex flex-wrap items-center gap-2 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 py-2 text-xs dark:border-[#283140] dark:bg-[#0D1117]">
              <label className="flex items-center gap-1.5 text-[#525C6E] dark:text-[#93A0B4]">
                <span>Thinking</span>
                <select
                  value={thinkingDepth}
                  onChange={(e) =>
                    onThinkingDepthChange?.(e.target.value as ThinkingDepth)
                  }
                  className="rounded-lg border border-[#DDE2E8] bg-white px-2 py-1 text-xs font-medium text-[#141923] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                >
                  <option value="auto">Auto</option>
                  <option value="minimal">Instant</option>
                  <option value="low">Fast</option>
                  <option value="medium">Balanced</option>
                  <option value="high">Deep</option>
                </select>
              </label>

              <label className="flex items-center gap-1.5 text-[#525C6E] dark:text-[#93A0B4]">
                <span>Style</span>
                <select
                  value={responseStyle}
                  onChange={(e) =>
                    onResponseStyleChange?.(e.target.value as ResponseStyle)
                  }
                  className="rounded-lg border border-[#DDE2E8] bg-white px-2 py-1 text-xs font-medium text-[#141923] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                >
                  <option value="balanced">Balanced</option>
                  <option value="concise">Concise</option>
                  <option value="detailed">Detailed</option>
                  <option value="hinglish">Hinglish</option>
                </select>
              </label>

              {onToggleNeuralTts && (
                <button
                  type="button"
                  onClick={onToggleNeuralTts}
                  aria-pressed={neuralTtsEnabled}
                  className={`inline-flex items-center gap-1 rounded-lg border px-2 py-1 text-xs font-medium transition-colors ${
                    neuralTtsEnabled
                      ? "border-[#0F5C6E]/40 bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#38A3B8]/40 dark:bg-[#132C34] dark:text-[#38A3B8]"
                      : "border-[#DDE2E8] bg-white text-[#525C6E] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#93A0B4]"
                  }`}
                >
                  <Volume2 className="h-3.5 w-3.5" />
                  <span>{neuralTtsEnabled ? "AI Voice On" : "Browser Voice"}</span>
                </button>
              )}

              {neuralTtsEnabled && onVoiceNameChange && (
                <select
                  value={voiceName}
                  onChange={(e) => onVoiceNameChange(e.target.value)}
                  aria-label="Choose AI read-aloud voice"
                  className="rounded-lg border border-[#DDE2E8] bg-white px-2 py-1 text-xs font-medium text-[#141923] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                >
                  {voiceOptions.map((v) => (
                    <option key={v.id} value={v.id}>
                      {v.label}
                    </option>
                  ))}
                </select>
              )}

              {onExportChatMarkdown && messages.length > 1 && (
                <button
                  type="button"
                  onClick={onExportChatMarkdown}
                  className="ml-auto inline-flex items-center gap-1 rounded-lg border border-[#DDE2E8] bg-white px-2.5 py-1 text-xs font-medium text-[#141923] hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
                >
                  <Download className="h-3.5 w-3.5" />
                  <span>Export .md</span>
                </button>
              )}
            </div>
          )}

          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex min-w-0 items-center gap-1 overflow-x-auto subtle-scroll">
              {visibleModes.map((mode) => {
                const active = activeMode === mode.id;
                return (
                  <button
                    key={mode.id}
                    type="button"
                    onClick={() => onModeChange(mode.id)}
                    className={`min-h-[30px] shrink-0 whitespace-nowrap rounded-md px-2.5 py-1 text-[11px] font-medium transition-colors ${
                      active
                        ? "bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#132C34] dark:text-[#38A3B8]"
                        : "text-[#525C6E] hover:bg-[#EDF0F4] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#E8EEF5]"
                    }`}
                  >
                    {mode.label}
                  </button>
                );
              })}
            </div>
            <p className="truncate text-[11px] text-[#525C6E] dark:text-[#93A0B4]">
              <strong className="font-medium text-[#141923] dark:text-[#E8EEF5]">
                {activeAgentInfo.name}:
              </strong>{" "}
              {activeMode !== "chat" ? activeModeInfo.shortHint : activeAgentInfo.tagline}
              {thinkingDepth !== "auto" ? ` · ${thinkingDepth}` : ""}
              {lowDataMode ? " · Low-data" : ""}
            </p>
          </div>
        </div>
      </div>

      {/* Scrollable Message Feed */}
      <div className="min-h-0 flex-1 overflow-y-auto px-4 py-5 subtle-scroll sm:px-6">
        <div className="mx-auto flex max-w-4xl flex-col gap-5">
          {messages.map((msg, index) => {
            const isUser = msg.role === "user";
            const isSpeaking = speakingId === msg.id;
            const looksLikePlan =
              !isUser &&
              (msg.mode === "plan" ||
                /timetable|schedule|time\s*\|/i.test(msg.content));
            const isBusy = busyActionId === msg.id;

            return (
              <article
                key={msg.id}
                className={`flex flex-col ${isUser ? "items-end" : "items-start"}`}
              >
                <div
                  className={`mb-1 flex items-center gap-2 text-xs text-[#525C6E] dark:text-[#93A0B4] ${
                    isUser ? "justify-end" : "justify-start"
                  }`}
                >
                  {!isUser && (() => {
                    const isLatestAssistant =
                      msg.id === messages[messages.length - 1]?.id;
                    const orbState = isSpeaking
                      ? "speaking"
                      : isStreaming && isLatestAssistant
                      ? msg.content
                        ? "speaking"
                        : "thinking"
                      : "idle";
                    return (
                      <AnkitaOrb
                        state={orbState}
                        level={orbState === "speaking" ? 0.55 : 0}
                        size="xs"
                      />
                    );
                  })()}
                  <span className="font-medium text-[#141923] dark:text-[#E8EEF5]">
                    {isUser ? profile.name.trim() || "You" : "Ankita"}
                  </span>
                  {!isUser && msg.agentId && msg.agentId !== "general" && (
                    <>
                      <span aria-hidden="true">·</span>
                      <span className="font-medium text-[#0F5C6E] dark:text-[#38A3B8]">
                        {getAgentById(msg.agentId).shortLabel}
                      </span>
                    </>
                  )}
                  {msg.mode && msg.mode !== "chat" && (
                    <>
                      <span aria-hidden="true">·</span>
                      <span className="capitalize">{msg.mode} mode</span>
                    </>
                  )}
                  {msg.isLocalCommand && (
                    <>
                      <span aria-hidden="true">·</span>
                      <span>Zero-quota tool</span>
                    </>
                  )}
                  <span aria-hidden="true">·</span>
                  <span className="tabular-nums">{formatTime(msg.createdAt)}</span>
                  {onEditResendMessage && isUser && !isStreaming && (
                    <button
                      type="button"
                      onClick={() => {
                        setEditingUserMsgId(msg.id);
                        setEditingUserText(msg.content);
                      }}
                      aria-label="Edit message"
                      title="Edit and resend this message"
                      className="ml-0.5 inline-flex h-6 w-6 items-center justify-center rounded-md text-[#525C6E] opacity-70 transition-colors hover:bg-[#EDF0F4] hover:text-[#0F5C6E] hover:opacity-100 dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#38A3B8]"
                    >
                      <Pencil className="h-3 w-3" />
                    </button>
                  )}
                  {onDeleteMessage && !isStreaming && msg.id !== "greeting-initial" && (
                    <button
                      type="button"
                      onClick={() => onDeleteMessage(msg.id)}
                      aria-label="Delete message"
                      title="Delete this message"
                      className="ml-0.5 inline-flex h-6 w-6 items-center justify-center rounded-md text-[#525C6E] opacity-70 transition-colors hover:bg-rose-50 hover:text-rose-600 hover:opacity-100 dark:text-[#93A0B4] dark:hover:bg-rose-950/40 dark:hover:text-rose-400"
                    >
                      <Trash2 className="h-3 w-3" />
                    </button>
                  )}
                </div>

                {isUser ? (
                  editingUserMsgId === msg.id ? (
                    <form
                      onSubmit={(e) => {
                        e.preventDefault();
                        const clean = editingUserText.trim();
                        if (!clean || !onEditResendMessage) return;
                        setEditingUserMsgId(null);
                        onEditResendMessage(msg.id, clean);
                      }}
                      className="w-full max-w-[88%] rounded-2xl border border-[#0F5C6E] bg-white p-2.5 sm:max-w-[75%] dark:border-[#38A3B8] dark:bg-[#151B23]"
                    >
                      <textarea
                        rows={2}
                        autoFocus
                        value={editingUserText}
                        onChange={(e) => setEditingUserText(e.target.value)}
                        className="w-full resize-none bg-transparent text-sm text-[#141923] focus:outline-none dark:text-[#E8EEF5]"
                      />
                      <div className="mt-2 flex justify-end gap-2">
                        <button
                          type="button"
                          onClick={() => setEditingUserMsgId(null)}
                          className="rounded-lg px-2.5 py-1 text-xs font-medium text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
                        >
                          Cancel
                        </button>
                        <button
                          type="submit"
                          disabled={!editingUserText.trim()}
                          className="rounded-lg bg-[#0F5C6E] px-3 py-1 text-xs font-medium text-white disabled:opacity-40 dark:bg-[#38A3B8] dark:text-[#0B1117]"
                        >
                          Save & Resend
                        </button>
                      </div>
                    </form>
                  ) : (
                    <div className="max-w-[88%] rounded-2xl bg-[#0F5C6E] px-4 py-3 text-[15px] leading-relaxed text-white sm:max-w-[75%] dark:bg-[#1E6A7C]">
                      {msg.imagePreview && (
                        <img
                          src={msg.imagePreview}
                          alt="Attached study problem"
                          referrerPolicy="no-referrer"
                          className="mb-2.5 max-h-56 rounded-lg object-contain"
                        />
                      )}
                      {msg.attachmentName && !msg.imagePreview && (
                        <div className="mb-2 inline-flex items-center gap-1.5 rounded-lg bg-white/15 px-2.5 py-1 text-xs font-medium">
                          {msg.attachmentKind === "audio" ? (
                            <FileAudio className="h-3.5 w-3.5 shrink-0" />
                          ) : (
                            <FileText className="h-3.5 w-3.5 shrink-0" />
                          )}
                          <span className="max-w-[200px] truncate">{msg.attachmentName}</span>
                        </div>
                      )}
                      <p className="whitespace-pre-wrap">{msg.content}</p>
                    </div>
                  )
                ) : (
                  <div
                    className={`w-full max-w-[96%] rounded-2xl border px-4 py-3.5 sm:max-w-[86%] ${
                      msg.error
                        ? "border-amber-300 bg-amber-50 dark:border-amber-800/70 dark:bg-amber-950/30"
                        : "border-[#DDE2E8] bg-white dark:border-[#283140] dark:bg-[#151B23]"
                    }`}
                  >
                    {(() => {
                      const prevMsg = messages[index - 1];
                      const prevUserText =
                        prevMsg && prevMsg.role === "user" ? prevMsg.content : "";
                      const { body } = msg.content
                        ? isStreaming && msg.id === messages[messages.length - 1]?.id
                          ? parseNextPrompt(msg.content)
                          : extractOptionalNextPrompt(
                              msg.content,
                              prevUserText,
                              Boolean(msg.isLocalCommand)
                            )
                        : { body: "" };
                      return body ? (
                        <div className="ankita-prose">
                          <ReactMarkdown remarkPlugins={[remarkGfm]}>
                            {body}
                          </ReactMarkdown>
                        </div>
                      ) : (
                        <div className="flex items-center gap-3 py-0.5">
                          <AnkitaOrb state="thinking" size="sm" />
                          <span className="text-sm font-medium text-[#525C6E] dark:text-[#93A0B4]">
                            {streamingStatus || "Thinking..."}
                          </span>
                        </div>
                      );
                    })()}

                    {msg.imagePreview && (
                      <div className="mb-3 overflow-hidden rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] dark:border-[#283140] dark:bg-[#0D1117]">
                        <img
                          src={msg.imagePreview}
                          alt={msg.attachmentName || "Generated image"}
                          referrerPolicy="no-referrer"
                          className="max-h-96 w-full object-contain"
                        />
                        <div className="flex items-center justify-between border-t border-[#DDE2E8] px-3 py-1.5 text-[11px] text-[#525C6E] dark:border-[#283140] dark:text-[#93A0B4]">
                          <span className="truncate pr-2">
                            {msg.attachmentName || "Generated image"}
                          </span>
                          <a
                            href={msg.imagePreview}
                            download="ankita-generated-image.jpg"
                            className="inline-flex shrink-0 items-center gap-1 font-medium text-[#0F5C6E] hover:underline dark:text-[#38A3B8]"
                          >
                            <Download className="h-3 w-3" />
                            Save
                          </a>
                        </div>
                      </div>
                    )}

                    {msg.pipeline && msg.pipeline.length > 0 && (
                      <PipelineTraceBar stages={msg.pipeline} />
                    )}

                    {/* Safe clickable portal cards returned by local commands */}
                    {msg.actionLinks && msg.actionLinks.length > 0 && (
                      <div className="mt-3.5 grid gap-2 border-t border-[#DDE2E8] pt-3 dark:border-[#283140]">
                        {msg.actionLinks.map((link) => {
                          const isExternal = link.external !== false;
                          return (
                            <a
                              key={`${link.url}-${link.label}`}
                              href={link.url}
                              target={isExternal ? "_blank" : undefined}
                              rel={isExternal ? "noopener noreferrer" : undefined}
                              className="flex min-h-[44px] items-center justify-between gap-3 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 py-2.5 transition-colors hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#0D1117] dark:hover:border-[#38A3B8]"
                            >
                              <div className="min-w-0">
                                <p className="truncate text-sm font-semibold text-[#0F5C6E] dark:text-[#38A3B8]">
                                  {link.label}
                                </p>
                                <p className="truncate text-xs text-[#525C6E] dark:text-[#93A0B4]">
                                  {link.description}
                                </p>
                              </div>
                              <ExternalLink className="h-4 w-4 shrink-0 text-[#525C6E] dark:text-[#93A0B4]" />
                            </a>
                          );
                        })}
                      </div>
                    )}

                    {/* Live web grounded source citations */}
                    {msg.sources && msg.sources.length > 0 && (
                      <div className="mt-3.5 border-t border-[#EDF0F4] pt-2.5 dark:border-[#232C3A]">
                        <p className="mb-1.5 text-[11px] font-medium text-[#525C6E] dark:text-[#93A0B4]">
                          Sources
                        </p>
                        <div className="flex flex-wrap gap-2">
                          {msg.sources.map((src) => {
                            let host = src.url;
                            try {
                              host = new URL(src.url).hostname.replace(/^www\./, "");
                            } catch {
                              // Keep raw URL
                            }
                            return (
                              <a
                                key={src.url}
                                href={src.url}
                                target="_blank"
                                rel="noopener noreferrer"
                                className="inline-flex max-w-[240px] items-center gap-1 truncate rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 py-1 text-xs text-[#0F5C6E] transition-colors hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#38A3B8] dark:hover:border-[#38A3B8]"
                              >
                                <span className="truncate">{src.title || host}</span>
                                <ExternalLink className="h-3 w-3 shrink-0" />
                              </a>
                            );
                          })}
                        </div>
                      </div>
                    )}

                    {/* Functional actions on completed assistant messages */}
                    {!isStreaming && msg.content && msg.id !== "greeting-initial" && !msg.error && (
                      <div className="mt-3 flex flex-wrap items-center gap-1 border-t border-[#EDF0F4] pt-2.5 dark:border-[#232C3A]">
                        <button
                          type="button"
                          onClick={() =>
                            isSpeaking
                              ? onStopSpeak()
                              : onSpeak(msg.id, parseNextPrompt(msg.content).body)
                          }
                          className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium text-[#525C6E] transition-colors hover:bg-[#EDF0F4] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#E8EEF5]"
                        >
                          {isSpeaking ? (
                            <Square className="h-3.5 w-3.5" />
                          ) : (
                            <Volume2 className="h-3.5 w-3.5" />
                          )}
                          <span>{isSpeaking ? "Stop" : "Listen"}</span>
                        </button>

                        <button
                          type="button"
                          onClick={() => handleCopy(msg.id, parseNextPrompt(msg.content).body)}
                          className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium text-[#525C6E] transition-colors hover:bg-[#EDF0F4] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#E8EEF5]"
                        >
                          {copiedId === msg.id ? (
                            <Check className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" />
                          ) : (
                            <Copy className="h-3.5 w-3.5" />
                          )}
                          <span>{copiedId === msg.id ? "Copied" : "Copy"}</span>
                        </button>

                        {onRegenerateLast &&
                          !msg.isLocalCommand &&
                          msg.id === messages[messages.length - 1]?.id && (
                            <button
                              type="button"
                              onClick={onRegenerateLast}
                              className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium text-[#525C6E] transition-colors hover:bg-[#EDF0F4] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#E8EEF5]"
                            >
                              <RotateCcw className="h-3.5 w-3.5" />
                              <span>Regenerate</span>
                            </button>
                          )}

                        {!msg.isLocalCommand && (
                          <>
                            <button
                              type="button"
                              onClick={() => onSend("explain more")}
                              className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium text-[#525C6E] transition-colors hover:bg-[#EDF0F4] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#E8EEF5]"
                            >
                              <span>Explain more</span>
                            </button>

                            <button
                              type="button"
                              disabled={isBusy}
                              onClick={() => void onCreateFlashcards(msg)}
                              className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium text-[#0F5C6E] transition-colors hover:bg-[#E6F2F4] disabled:opacity-50 dark:text-[#38A3B8] dark:hover:bg-[#132C34]"
                            >
                              <Layers className="h-3.5 w-3.5" />
                              <span>{isBusy ? "Saving..." : "Make flashcards"}</span>
                            </button>

                            {looksLikePlan && (
                              <button
                                type="button"
                                disabled={isBusy}
                                onClick={() => void onExtractTimetable(msg)}
                                className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium text-[#0F5C6E] transition-colors hover:bg-[#E6F2F4] disabled:opacity-50 dark:text-[#38A3B8] dark:hover:bg-[#132C34]"
                              >
                                <CalendarPlus className="h-3.5 w-3.5" />
                                <span>Save to timetable</span>
                              </button>
                            )}

                            <button
                              type="button"
                              onClick={() => onTrackWeakFromMessage(msg)}
                              className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium text-[#525C6E] transition-colors hover:bg-[#EDF0F4] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#E8EEF5]"
                            >
                              <BookmarkPlus className="h-3.5 w-3.5" />
                              <span>Track weak topic</span>
                            </button>

                            {onSaveMessageToMemory && (
                              <button
                                type="button"
                                onClick={() =>
                                  onSaveMessageToMemory(parseNextPrompt(msg.content).body)
                                }
                                className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium text-[#525C6E] transition-colors hover:bg-[#EDF0F4] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#E8EEF5]"
                              >
                                <Brain className="h-3.5 w-3.5" />
                                <span>Remember</span>
                              </button>
                            )}
                          </>
                        )}
                      </div>
                    )}
                  </div>
                )}

                {/* Clickable recommended next prompt — only shown when genuinely helpful */}
                {!isUser &&
                  !isStreaming &&
                  !msg.error &&
                  msg.content &&
                  msg.id !== "greeting-initial" &&
                  msg.id === messages[messages.length - 1]?.id &&
                  (() => {
                    const prevMsg = messages[index - 1];
                    const prevUserText =
                      prevMsg && prevMsg.role === "user" ? prevMsg.content : "";
                    const { nextPrompt } = extractOptionalNextPrompt(
                      msg.content,
                      prevUserText,
                      Boolean(msg.isLocalCommand)
                    );
                    if (!nextPrompt) return null;
                    const justPasted = pastedPromptMsgId === msg.id;

                    return (
                      <div className="mt-2 w-full max-w-[96%] sm:max-w-[86%]">
                        <div className="flex items-center gap-1.5 rounded-2xl border border-[#0F5C6E]/30 bg-[#E6F2F4]/55 p-1.5 transition-colors hover:border-[#0F5C6E]/65 dark:border-[#38A3B8]/35 dark:bg-[#132C34]/60 dark:hover:border-[#38A3B8]/70">
                          <button
                            type="button"
                            onClick={() => loadPromptIntoComposer(nextPrompt, msg.id)}
                            title="Tap to insert into message box"
                            className="flex min-h-[36px] min-w-0 flex-1 items-center gap-2 rounded-xl px-2.5 text-left text-xs font-medium text-[#0F5C6E] transition-colors hover:bg-white/60 active:scale-[0.99] dark:text-[#BCECF5] dark:hover:bg-white/5"
                          >
                            {justPasted ? (
                              <Check className="h-3.5 w-3.5 shrink-0 text-emerald-600 dark:text-emerald-400" />
                            ) : (
                              <Sparkles className="h-3.5 w-3.5 shrink-0 text-[#0F5C6E] dark:text-[#6EE7F0]" />
                            )}
                            <span className="min-w-0 flex-1 leading-snug">
                              {nextPrompt}
                            </span>
                            <span className="shrink-0 text-[11px] font-normal text-[#0F5C6E]/75 dark:text-[#9CE2EE]/75">
                              {justPasted ? "In chat box" : "Tap to type"}
                            </span>
                          </button>
                          <button
                            type="button"
                            onClick={() => onSend(nextPrompt)}
                            title="Send suggested command now"
                            aria-label="Send suggested prompt"
                            className="flex h-8 w-8 shrink-0 items-center justify-center rounded-xl bg-[#0F5C6E] text-white transition-colors hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                          >
                            <ArrowUp className="h-4 w-4" />
                          </button>
                        </div>
                      </div>
                    );
                  })()}
              </article>
            );
          })}

          {/* Clean Dynamic Starter Prompts for the Active Agent */}
          {showWelcomeStarters && (
            <section className="pt-2">
              <div className="mb-4 flex items-center gap-3.5">
                <AnkitaOrb state="idle" size="md" />
                <div>
                  <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#E8EEF5]">
                    {activeAgentInfo.name}
                  </h2>
                  <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
                    {activeAgentInfo.tagline}
                  </p>
                </div>
              </div>
              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-3">
                {activeAgentInfo.starters.map((item) => (
                  <button
                    key={item.title}
                    type="button"
                    onClick={() => {
                      if (item.mode) onModeChange(item.mode);
                      onSend(item.prompt);
                    }}
                    className="flex min-h-[68px] flex-col items-start justify-between rounded-xl border border-[#DDE2E8] bg-white p-3.5 text-left transition-colors hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#151B23] dark:hover:border-[#38A3B8]"
                  >
                    <span className="text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
                      {item.title}
                    </span>
                    <span className="mt-1 line-clamp-1 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                      {item.prompt}
                    </span>
                  </button>
                ))}
              </div>
              <p className="mt-4 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                Instant offline commands: try{" "}
                <button
                  type="button"
                  onClick={() => onSend("timer 25")}
                  className="font-mono font-medium text-[#0F5C6E] underline underline-offset-2 dark:text-[#38A3B8]"
                >
                  timer 25
                </button>
                ,{" "}
                <button
                  type="button"
                  onClick={() => onSend("open ncert")}
                  className="font-mono font-medium text-[#0F5C6E] underline underline-offset-2 dark:text-[#38A3B8]"
                >
                  open ncert
                </button>
                ,{" "}
                <button
                  type="button"
                  onClick={() => onSend("calc 15% of 480")}
                  className="font-mono font-medium text-[#0F5C6E] underline underline-offset-2 dark:text-[#38A3B8]"
                >
                  calc 15% of 480
                </button>
                , or{" "}
                <button
                  type="button"
                  onClick={() => onSend("help")}
                  className="font-mono font-medium text-[#0F5C6E] underline underline-offset-2 dark:text-[#38A3B8]"
                >
                  help
                </button>
                .
              </p>
            </section>
          )}

          <div ref={bottomRef} />
        </div>
      </div>

      {/* Composer */}
      <div className="shrink-0 border-t border-[#DDE2E8] bg-white px-3 py-2.5 dark:border-[#283140] dark:bg-[#151B23] sm:px-6 sm:py-3">
        <div className="mx-auto max-w-4xl">
          {recommendedAgentInfo && liveRecommendation && (
            <div className="mb-2 flex items-center justify-between gap-2 rounded-xl border border-[#0F5C6E]/30 bg-[#E6F2F4]/70 px-3 py-1.5 text-xs dark:border-[#38A3B8]/35 dark:bg-[#132C34]/70">
              <div className="flex min-w-0 items-center gap-2">
                {(() => {
                  const RecIcon = AGENT_ICONS[recommendedAgentInfo.id];
                  return <RecIcon className="h-3.5 w-3.5 shrink-0 text-[#0F5C6E] dark:text-[#38A3B8]" />;
                })()}
                <p className="truncate text-[#141923] dark:text-[#E8EEF5]">
                  {autoSwitchAgent ? (
                    <>
                      Auto-switching to <strong>{recommendedAgentInfo.name}</strong>
                    </>
                  ) : (
                    <>
                      Recommended: <strong>{recommendedAgentInfo.name}</strong>
                    </>
                  )}
                  <span className="hidden text-[#525C6E] sm:inline dark:text-[#93A0B4]">
                    {" "}
                    — {liveRecommendation.reason}
                  </span>
                </p>
              </div>
              <button
                type="button"
                onClick={() => onAgentChange(recommendedAgentInfo.id)}
                className="min-h-[28px] shrink-0 whitespace-nowrap rounded-lg bg-[#0F5C6E] px-2.5 text-[11px] font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
              >
                Switch now
              </button>
            </div>
          )}

          {showingMentionMenu && (
            <div className="mb-2 flex items-center gap-1.5 overflow-x-auto pb-1 subtle-scroll">
              {AI_AGENTS.map((agent) => (
                <button
                  key={agent.id}
                  type="button"
                  onClick={() => {
                    onAgentChange(agent.id);
                    setInput(`${agent.mention} `);
                    textareaRef.current?.focus();
                  }}
                  className="shrink-0 whitespace-nowrap rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 py-1 font-mono text-xs text-[#0F5C6E] hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#38A3B8]"
                >
                  {agent.mention} · {agent.shortLabel}
                </button>
              ))}
            </div>
          )}

          {showingSlashMenu && (
            <div className="mb-2 flex items-center gap-1.5 overflow-x-auto pb-1 subtle-scroll">
              {QUICK_COMMANDS.map((cmd) => (
                <button
                  key={cmd}
                  type="button"
                  onClick={() => {
                    setInput("");
                    onSend(cmd);
                  }}
                  className="shrink-0 whitespace-nowrap rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 py-1 font-mono text-xs text-[#141923] hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                >
                  {cmd}
                </button>
              ))}
            </div>
          )}

          {pendingAttachment && (
            <div className="mb-2 inline-flex max-w-full items-center gap-2 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-1.5 dark:border-[#283140] dark:bg-[#0D1117]">
              {pendingAttachment.previewUrl ? (
                <img
                  src={pendingAttachment.previewUrl}
                  alt="Attachment preview"
                  className="h-12 w-12 rounded-lg object-cover"
                />
              ) : (
                <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-[#E6F2F4] text-[#0F5C6E] dark:bg-[#132C34] dark:text-[#38A3B8]">
                  {pendingAttachment.kind === "audio" ? (
                    <FileAudio className="h-5 w-5" />
                  ) : (
                    <FileText className="h-5 w-5" />
                  )}
                </div>
              )}
              <span className="max-w-[200px] truncate text-xs text-[#525C6E] dark:text-[#93A0B4]">
                {pendingAttachment.fileName ||
                  (pendingAttachment.kind === "image"
                    ? "Photo ready (compressed)"
                    : "File attached")}
              </span>
              <button
                type="button"
                aria-label="Remove attachment"
                onClick={() => setPendingAttachment(null)}
                className="flex h-8 w-8 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
          )}

          {voiceError && (
            <p className="mb-1.5 text-xs text-amber-700 dark:text-amber-400">
              {voiceError}
            </p>
          )}

          {(isListening || isTranscribing) && (
            <div className="mb-1.5 flex items-center gap-2 text-xs font-medium text-[#0F5C6E] dark:text-[#38A3B8]">
              {isTranscribing ? (
                <>
                  <Loader2 className="h-3.5 w-3.5 animate-spin" />
                  <span>Transcribing voice note with AI...</span>
                </>
              ) : (
                <>
                  <span className="h-2 w-2 rounded-full bg-red-500 animate-pulse" />
                  <span>Recording voice note ({recordSeconds}s) — tap mic to stop</span>
                </>
              )}
            </div>
          )}

          {extensionSuggestions.length > 0 && (
            <div
              role="listbox"
              aria-label="App extensions"
              className="mb-2 max-h-56 overflow-y-auto rounded-2xl border border-[#DDE2E8] bg-white p-1.5 shadow-xl subtle-scroll dark:border-[#1E2940] dark:bg-[#0B101B]"
            >
              <p className="px-2.5 py-1 text-[10px] font-semibold tracking-wide text-[#525C6E] uppercase dark:text-[#94A3B8]">
                App Extensions
              </p>
              <div className="grid gap-0.5 sm:grid-cols-2">
                {extensionSuggestions.map((ext) => (
                  <button
                    key={ext.id}
                    type="button"
                    role="option"
                    onClick={() => {
                      if (ext.id === "docs") {
                        setInput("");
                        fileInputRef.current?.click();
                        return;
                      }
                      const next = ext.id === "device" || ext.id === "live" || ext.id === "calendar" || ext.id === "drive"
                        ? `${ext.handle}`
                        : `${ext.handle} `;
                      loadPromptIntoComposer(next);
                    }}
                    className="flex items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left transition-colors hover:bg-[#F6F7F9] dark:hover:bg-[#121A2B]"
                  >
                    <div className="min-w-0">
                      <p className="text-xs font-semibold text-[#0F5C6E] dark:text-[#22D3EE]">
                        {ext.handle}
                      </p>
                      <p className="truncate text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                        {ext.hint}
                      </p>
                    </div>
                  </button>
                ))}
              </div>
            </div>
          )}

          <form
            onSubmit={handleSubmit}
            onDragOver={(e) => {
              e.preventDefault();
              setIsDragging(true);
            }}
            onDragLeave={() => setIsDragging(false)}
            onDrop={(e) => {
              e.preventDefault();
              setIsDragging(false);
              const file = e.dataTransfer.files?.[0];
              if (file) void attachFile(file);
            }}
            className={`flex items-end gap-2 rounded-2xl border bg-[#F6F7F9] p-1.5 transition-all focus-within:border-[#0F5C6E] dark:bg-[#0D1117] dark:focus-within:border-[#38A3B8] ${
              isDragging
                ? "border-[#0F5C6E] bg-[#E6F2F4]/60 ring-2 ring-[#0F5C6E]/30 dark:border-[#38A3B8] dark:bg-[#132C34]/60"
                : composerPulse
                ? "border-[#0F5C6E] ring-2 ring-[#0F5C6E]/25 dark:border-[#38A3B8] dark:ring-[#38A3B8]/30"
                : "border-[#DDE2E8] dark:border-[#283140]"
            }`}
          >
            <input
              ref={fileInputRef}
              type="file"
              accept="image/*,application/pdf,.txt,.md,.csv,.json,.js,.ts,.tsx,.jsx,.py,.html,.css,audio/*"
              className="hidden"
              onChange={handleFileChange}
            />

            <button
              type="button"
              onClick={() => fileInputRef.current?.click()}
              title="Attach photo, PDF, document, code file, or audio clip"
              aria-label="Attach photo, document, or audio"
              className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl text-[#525C6E] transition-colors hover:bg-[#E2E6EC] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#E8EEF5]"
            >
              {pendingAttachment?.kind === "document" ? (
                <Paperclip className="h-5 w-5 text-[#0F5C6E] dark:text-[#38A3B8]" />
              ) : (
                <ImagePlus className="h-5 w-5" />
              )}
            </button>

            <button
              type="button"
              onClick={() => void toggleVoice()}
              disabled={isTranscribing}
              title={
                isListening
                  ? "Stop recording & transcribe"
                  : "Record voice note (Hindi, Hinglish, or English)"
              }
              aria-label={isListening ? "Stop voice input" : "Start voice note recording"}
              className={`flex h-11 w-11 shrink-0 items-center justify-center rounded-xl transition-colors disabled:opacity-50 ${
                isListening
                  ? "bg-red-600 text-white"
                  : "text-[#525C6E] hover:bg-[#E2E6EC] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#E8EEF5]"
              }`}
            >
              {isTranscribing ? (
                <Loader2 className="h-5 w-5 animate-spin" />
              ) : isListening ? (
                <MicOff className="h-5 w-5" />
              ) : (
                <Mic className="h-5 w-5" />
              )}
            </button>

            <button
              type="button"
              onClick={() => loadPromptIntoComposer("@")}
              title="App Extensions (@Docs, @Research, @Image, @YouTube, @Maps)"
              aria-label="Insert @ app extension"
              className="flex h-11 w-9 shrink-0 items-center justify-center rounded-xl text-[#525C6E] transition-colors hover:bg-[#E2E6EC] hover:text-[#0F5C6E] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#22D3EE]"
            >
              <AtSign className="h-4 w-4" />
            </button>

            <textarea
              ref={textareaRef}
              rows={1}
              value={input}
              onPaste={handleComposerPaste}
              onChange={(e) => {
                setInput(e.target.value);
                e.target.style.height = "auto";
                e.target.style.height = `${Math.min(e.target.scrollHeight, 120)}px`;
              }}
              onKeyDown={handleKeyDown}
              placeholder={
                activeMode === "chat"
                  ? activeAgentInfo.placeholder
                  : `Type your ${activeMode} task for ${activeAgentInfo.name}...`
              }
              className="max-h-[120px] min-h-[44px] flex-1 resize-none bg-transparent py-2.5 text-[15px] leading-snug text-[#141923] placeholder:text-[#6B7689] focus:outline-none dark:text-[#E8EEF5] dark:placeholder:text-[#748298]"
            />

            {isStreaming ? (
              <button
                type="button"
                onClick={onStopStreaming}
                aria-label="Stop response"
                className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl bg-[#141923] text-white transition-opacity hover:opacity-90 dark:bg-[#E8EEF5] dark:text-[#0D1117]"
              >
                <Square className="h-4 w-4 fill-current" />
              </button>
            ) : (
              <button
                type="submit"
                disabled={!input.trim() && !pendingAttachment}
                aria-label="Send message"
                className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl bg-[#0F5C6E] text-white transition-colors hover:bg-[#0B4654] disabled:cursor-not-allowed disabled:opacity-40 dark:bg-[#38A3B8] dark:text-[#0B1117] dark:hover:bg-[#52B6CA]"
              >
                <ArrowUp className="h-5 w-5" />
              </button>
            )}
          </form>
        </div>
      </div>
    </div>
  );
}
