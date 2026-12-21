import React, { useEffect, useRef, useState } from "react";
import {
  Camera,
  CameraOff,
  Check,
  Copy,
  Download,
  ExternalLink,
  Languages,
  Mic,
  MicOff,
  Monitor,
  MonitorOff,
  Phone,
  PhoneOff,
  RefreshCw,
  Scan,
  Send,
  Shield,
  Smartphone,
  Sparkles,
  Square,
  Volume2,
  VolumeX,
  X,
} from "lucide-react";
import { AI_AGENTS } from "../lib/agents";
import {
  computeRmsLevel,
  downsampleFloat32,
  float32ToPcm16Base64,
  pcm16Base64ToFloat32,
} from "../lib/audioPcm";
import {
  downloadCompanionApk,
  downloadCompanionZip,
  fetchCompanionApkStatus,
  type CompanionApkStatus,
} from "../lib/companionDownload";
import { inferNextPrompt } from "../lib/nextPrompt";
import {
  getFriendlyMicErrorMessage,
  isVoiceStopCommand,
} from "../lib/voiceCommands";
import { AnkitaOrb } from "./AnkitaOrb";
import type { ActionLink, AgentId, StudentProfile, WeakTopic } from "../types";

export interface LiveToolCall {
  id?: string;
  name?: string;
  args?: Record<string, unknown>;
}

export interface LiveToolExecutionResult {
  summary: string;
  response: Record<string, unknown>;
  actionLinks?: ActionLink[];
}

export interface LiveTranscriptItem {
  id: string;
  role: "user" | "assistant" | "action";
  text: string;
  actionLinks?: ActionLink[];
}

interface VoiceAgentPanelProps {
  profile: StudentProfile;
  weakTopics: WeakTopic[];
  contactNames: string[];
  automationNames: string[];
  appNames: string[];
  memoryContext?: {
    sessionState?: string;
    longTermRecall?: string;
    operationalMemory?: string;
  };
  lowDataMode: boolean;
  autonomousMode?: boolean;
  customInstructions?: string;
  customTone?: string;
  activeGem?: { name: string; instructions: string } | null;
  activeAgent?: string;
  initialVoiceName?: string;
  initialStrictNoInterrupt?: boolean;
  autoStart?: boolean;
  bridgePairCode?: string;
  bridgePairUrl?: string;
  bridgeOnline?: boolean;
  onCopyBridgeCode?: () => void;
  onCopyBridgeUrl?: () => void;
  lastScreenAction?: {
    action: string;
    x?: number;
    y?: number;
    text?: string;
    at: number;
  } | null;
  onExecuteTool: (call: LiveToolCall) => LiveToolExecutionResult | Promise<LiveToolExecutionResult>;
  onSaveTranscript: (items: LiveTranscriptItem[]) => void;
  onSendDictationToChat?: (text: string) => void;
  onVoiceNameChange?: (voice: string) => void;
  onStrictToggle?: (strict: boolean) => void;
  onAgentChange?: (agentId: AgentId) => void;
  onClose: () => void;
}

type LiveMode = "assistant" | "translate" | "transcribe";
type LiveThinkingOption = "minimal" | "low" | "medium" | "high";
type VisionSource = "none" | "camera" | "screen";
type ConnectionState = "idle" | "connecting" | "listening" | "speaking" | "error";

const DEFAULT_VOICES = [
  { id: "Kore", label: "Kore (Warm)" },
  { id: "Zephyr", label: "Zephyr (Bright)" },
  { id: "Aoede", label: "Aoede (Calm)" },
  { id: "Leda", label: "Leda (Soft)" },
  { id: "Puck", label: "Puck (Lively)" },
  { id: "Charon", label: "Charon (Deep)" },
  { id: "Fenrir", label: "Fenrir (Bold)" },
  { id: "Orus", label: "Orus (Steady)" },
];

const TRANSLATE_LANGUAGES = [
  { code: "en", label: "English" },
  { code: "hi", label: "Hindi" },
  { code: "bn", label: "Bengali" },
  { code: "ta", label: "Tamil" },
  { code: "te", label: "Telugu" },
  { code: "mr", label: "Marathi" },
  { code: "gu", label: "Gujarati" },
  { code: "pa", label: "Punjabi" },
  { code: "ur", label: "Urdu" },
  { code: "es", label: "Spanish" },
  { code: "fr", label: "French" },
  { code: "de", label: "German" },
  { code: "ja", label: "Japanese" },
  { code: "ar", label: "Arabic" },
];

export function VoiceAgentPanel({
  profile,
  weakTopics,
  contactNames,
  automationNames,
  appNames,
  memoryContext,
  lowDataMode,
  autonomousMode = false,
  customInstructions = "",
  customTone = "balanced",
  activeGem = null,
  activeAgent = "general",
  initialVoiceName = "Kore",
  initialStrictNoInterrupt = false,
  autoStart = false,
  bridgePairCode,
  bridgePairUrl,
  bridgeOnline = false,
  onCopyBridgeCode,
  onCopyBridgeUrl,
  lastScreenAction,
  onExecuteTool,
  onSaveTranscript,
  onSendDictationToChat,
  onVoiceNameChange,
  onStrictToggle,
  onAgentChange,
  onClose,
}: VoiceAgentPanelProps) {
  const [status, setStatus] = useState<ConnectionState>("idle");
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [apkStatus, setApkStatus] = useState<CompanionApkStatus | null>(null);
  const [checkingApk, setCheckingApk] = useState(false);
  const [downloadingApk, setDownloadingApk] = useState(false);
  const [downloadingCompanion, setDownloadingCompanion] = useState(false);
  const [companionDownloadError, setCompanionDownloadError] = useState<string | null>(null);
  const [copiedPairField, setCopiedPairField] = useState<"url" | "code" | null>(null);
  const pairUrl =
    (bridgePairUrl && bridgePairUrl.trim()) ||
    (typeof window !== "undefined" ? window.location.origin : "");
  const isPreviewPairHost = /^https?:\/\/ais-(dev|pre)-/i.test(pairUrl);

  const handleCopyPairField = (field: "url" | "code") => {
    const value = field === "url" ? pairUrl : bridgePairCode || "";
    if (!value) return;
    if (field === "url" && onCopyBridgeUrl) {
      onCopyBridgeUrl();
    } else if (field === "code" && onCopyBridgeCode) {
      onCopyBridgeCode();
    } else {
      void navigator.clipboard?.writeText(value).catch(() => undefined);
    }
    setCopiedPairField(field);
    window.setTimeout(() => {
      setCopiedPairField((curr) => (curr === field ? null : curr));
    }, 1800);
  };

  const [liveMode, setLiveMode] = useState<LiveMode>("assistant");
  const [targetLang, setTargetLang] = useState("hi");
  const [thinkingLevel, setThinkingLevel] = useState<LiveThinkingOption>("minimal");
  const [selectedAgent, setSelectedAgent] = useState<string>(activeAgent);
  const [voiceOptions, setVoiceOptions] = useState(DEFAULT_VOICES);
  const [voiceName, setVoiceName] = useState(initialVoiceName);
  const [isMuted, setIsMuted] = useState(false);
  const [isSpeakerMuted, setIsSpeakerMuted] = useState(false);
  const [strictNoInterrupt, setStrictNoInterrupt] = useState(initialStrictNoInterrupt);
  const [visionSource, setVisionSource] = useState<VisionSource>("none");
  const [facingMode, setFacingMode] = useState<"environment" | "user">("environment");
  const [isDeepThinking, setIsDeepThinking] = useState(false);
  const [interimText, setInterimText] = useState("");
  const [transcript, setTranscript] = useState<LiveTranscriptItem[]>([]);
  const [typedText, setTypedText] = useState("");
  const [copiedTranscript, setCopiedTranscript] = useState(false);
  const [level, setLevel] = useState(0);

  // Refs for callbacks to avoid stale closures
  const wsRef = useRef<WebSocket | null>(null);
  const inputCtxRef = useRef<AudioContext | null>(null);
  const outputCtxRef = useRef<AudioContext | null>(null);
  const inputAnalyserRef = useRef<AnalyserNode | null>(null);
  const outputAnalyserRef = useRef<AnalyserNode | null>(null);
  const outputGainRef = useRef<GainNode | null>(null);
  const mediaStreamRef = useRef<MediaStream | null>(null);
  const videoStreamRef = useRef<MediaStream | null>(null);
  const videoElRef = useRef<HTMLVideoElement | null>(null);
  const videoCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const videoTimerRef = useRef<number | null>(null);
  const processorRef = useRef<ScriptProcessorNode | null>(null);
  const activeSourcesRef = useRef<Set<AudioBufferSourceNode>>(new Set());
  const nextStartTimeRef = useRef(0);
  const lastAudioStartAtMsRef = useRef(0);
  const lastAudioEndAtMsRef = useRef(0);
  const bargeInFramesRef = useRef(0);
  const turnSealRef = useRef(true);
  const statusRef = useRef<ConnectionState>(status);
  const isMutedRef = useRef(false);
  const isSpeakerMutedRef = useRef(false);
  const strictRef = useRef(strictNoInterrupt);
  const onExecuteToolRef = useRef(onExecuteTool);
  const transcriptEndRef = useRef<HTMLDivElement>(null);
  const quickInputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    statusRef.current = status;
  }, [status]);

  useEffect(() => {
    isMutedRef.current = isMuted;
  }, [isMuted]);

  useEffect(() => {
    isSpeakerMutedRef.current = isSpeakerMuted;
    if (outputGainRef.current && outputCtxRef.current) {
      outputGainRef.current.gain.setValueAtTime(
        isSpeakerMuted ? 0 : 1,
        outputCtxRef.current.currentTime
      );
    }
  }, [isSpeakerMuted]);

  useEffect(() => {
    strictRef.current = strictNoInterrupt;
  }, [strictNoInterrupt]);

  useEffect(() => {
    onExecuteToolRef.current = onExecuteTool;
  }, [onExecuteTool]);

  useEffect(() => {
    transcriptEndRef.current?.scrollIntoView({ behavior: "smooth", block: "end" });
  }, [transcript.length, interimText]);

  useEffect(() => {
    let active = true;
    void fetch("/api/voices")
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
    if (!bridgePairCode) return;
    let active = true;
    setCheckingApk(true);
    void fetchCompanionApkStatus()
      .then((res) => {
        if (active) setApkStatus(res);
      })
      .finally(() => {
        if (active) setCheckingApk(false);
      });
    return () => {
      active = false;
    };
  }, [bridgePairCode]);

  const stopVision = () => {
    if (videoTimerRef.current) {
      window.clearInterval(videoTimerRef.current);
      videoTimerRef.current = null;
    }
    if (videoStreamRef.current) {
      videoStreamRef.current.getTracks().forEach((t) => t.stop());
      videoStreamRef.current = null;
    }
    if (videoElRef.current) {
      videoElRef.current.srcObject = null;
    }
    setVisionSource("none");
  };

  const stopAudioPlayback = () => {
    for (const source of activeSourcesRef.current) {
      try {
        source.stop();
      } catch {
        // Ignore stopped sources
      }
    }
    activeSourcesRef.current.clear();
    bargeInFramesRef.current = 0;
    lastAudioEndAtMsRef.current = performance.now();
    if (outputCtxRef.current) {
      nextStartTimeRef.current = outputCtxRef.current.currentTime;
    } else {
      nextStartTimeRef.current = 0;
    }
  };

  const interruptAssistant = (notifyServer = true) => {
    const hadAudio = activeSourcesRef.current.size > 0;
    if (!hadAudio && statusRef.current !== "speaking") return;
    stopAudioPlayback();
    turnSealRef.current = true;
    setStatus("listening");
    setLevel(0.05);
    if (notifyServer && wsRef.current?.readyState === WebSocket.OPEN) {
      wsRef.current.send(JSON.stringify({ type: "interrupt" }));
    }
  };

  const cleanup = () => {
    stopVision();
    stopAudioPlayback();

    if (processorRef.current) {
      processorRef.current.onaudioprocess = null;
      try {
        processorRef.current.disconnect();
      } catch {
        // Ignore
      }
      processorRef.current = null;
    }

    if (mediaStreamRef.current) {
      for (const track of mediaStreamRef.current.getTracks()) {
        track.stop();
      }
      mediaStreamRef.current = null;
    }

    if (inputAnalyserRef.current) {
      try {
        inputAnalyserRef.current.disconnect();
      } catch {
        // Ignore
      }
      inputAnalyserRef.current = null;
    }

    if (outputAnalyserRef.current) {
      try {
        outputAnalyserRef.current.disconnect();
      } catch {
        // Ignore
      }
      outputAnalyserRef.current = null;
    }

    if (outputGainRef.current) {
      try {
        outputGainRef.current.disconnect();
      } catch {
        // Ignore
      }
      outputGainRef.current = null;
    }

    if (inputCtxRef.current) {
      void inputCtxRef.current.close().catch(() => undefined);
      inputCtxRef.current = null;
    }

    if (outputCtxRef.current) {
      void outputCtxRef.current.close().catch(() => undefined);
      outputCtxRef.current = null;
    }

    if (wsRef.current) {
      try {
        if (wsRef.current.readyState === WebSocket.OPEN) {
          wsRef.current.send(JSON.stringify({ type: "stop" }));
        }
        wsRef.current.close();
      } catch {
        // Ignore
      }
      wsRef.current = null;
    }

    setIsDeepThinking(false);
    setInterimText("");
    setLevel(0);
  };

  const autoStartedRef = useRef(false);

  useEffect(() => {
    if (autoStart && !autoStartedRef.current) {
      autoStartedRef.current = true;
      void startSession();
    }
    return () => {
      cleanup();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const appendTranscript = (
    role: LiveTranscriptItem["role"],
    text: string,
    actionLinks?: ActionLink[],
    preserveChunkSpacing = false
  ) => {
    const raw = preserveChunkSpacing ? text : text.trim();
    if (!raw || !raw.trim()) return;
    setTranscript((prev) => {
      const last = prev[prev.length - 1];
      if (
        !turnSealRef.current &&
        last &&
        last.role === role &&
        role !== "action" &&
        !actionLinks
      ) {
        const joined = preserveChunkSpacing
          ? `${last.text}${raw}`.replace(/ {2,}/g, " ")
          : `${last.text}${
              !last.text.endsWith(" ") && !raw.startsWith(" ") && last.text.length > 0
                ? " "
                : ""
            }${raw}`;
        return [...prev.slice(0, -1), { ...last, text: joined }];
      }
      turnSealRef.current = role === "action";
      return [
        ...prev,
        {
          id: `${role}-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
          role,
          text: raw.trimStart(),
          actionLinks,
        },
      ];
    });
  };

  const startVisionStream = async (source: "camera" | "screen", nextFacing = facingMode) => {
    if (visionSource === source && nextFacing === facingMode) {
      stopVision();
      return;
    }
    stopVision();
    setErrorMsg(null);
    try {
      let stream: MediaStream;
      if (source === "camera") {
        if (!navigator.mediaDevices?.getUserMedia) {
          throw new Error("Camera is not supported in this browser.");
        }
        try {
          stream = await navigator.mediaDevices.getUserMedia({
            video: { facingMode: nextFacing, width: { ideal: 640 }, height: { ideal: 480 } },
            audio: false,
          });
        } catch {
          stream = await navigator.mediaDevices.getUserMedia({
            video: { facingMode: nextFacing },
            audio: false,
          });
        }
      } else {
        if (!navigator.mediaDevices?.getDisplayMedia) {
          throw new Error(
            "Live screen sharing isn't supported in this browser. Try Desktop Chrome/Edge or switch to Camera mode."
          );
        }
        try {
          stream = await navigator.mediaDevices.getDisplayMedia({
            video: {
              width: { ideal: 1280, max: 1920 },
              height: { ideal: 720, max: 1080 },
              frameRate: { ideal: 5, max: 10 },
            },
            audio: false,
          });
        } catch (constraintErr) {
          const name = constraintErr instanceof Error ? constraintErr.name : "";
          if (name === "NotAllowedError" || name === "AbortError") {
            throw constraintErr;
          }
          // Retry with minimal constraints for maximum browser compatibility
          stream = await navigator.mediaDevices.getDisplayMedia({
            video: true,
            audio: false,
          });
        }
        stream.getVideoTracks().forEach((track) => {
          track.addEventListener("ended", () => {
            stopVision();
          });
        });
      }

      videoStreamRef.current = stream;
      setVisionSource(source);
      setFacingMode(nextFacing);
    } catch (err) {
      const name = err instanceof Error ? err.name : "";
      if (name === "NotAllowedError" || name === "AbortError") {
        setErrorMsg("Screen sharing was cancelled. Tap Share Screen anytime to try again.");
      } else {
        setErrorMsg(
          err instanceof Error ? err.message : "Could not start camera or screen share."
        );
      }
      stopVision();
    }
  };

  // Reliably bind the active MediaStream after the preview <video> element mounts
  useEffect(() => {
    if (visionSource === "none") return;
    const stream = videoStreamRef.current;
    const videoEl = videoElRef.current;
    if (!stream || !videoEl) return;

    videoEl.srcObject = stream;
    videoEl.muted = true;
    videoEl.playsInline = true;

    if (!videoCanvasRef.current) {
      videoCanvasRef.current = document.createElement("canvas");
    }
    const canvas = videoCanvasRef.current;

    const sendCurrentFrame = () => {
      const socket = wsRef.current;
      if (!socket || socket.readyState !== WebSocket.OPEN) return;
      if (socket.bufferedAmount > 320 * 1024) return;
      if (!videoEl.videoWidth || !videoEl.videoHeight) return;

      const maxDim = visionSource === "screen" ? 1280 : 640;
      const scale = Math.min(1, maxDim / Math.max(videoEl.videoWidth, videoEl.videoHeight));
      canvas.width = Math.max(1, Math.round(videoEl.videoWidth * scale));
      canvas.height = Math.max(1, Math.round(videoEl.videoHeight * scale));
      const ctx = canvas.getContext("2d");
      if (!ctx) return;
      ctx.drawImage(videoEl, 0, 0, canvas.width, canvas.height);
      const dataUrl = canvas.toDataURL("image/jpeg", visionSource === "screen" ? 0.78 : 0.65);
      const base64 = dataUrl.split(",")[1];
      if (base64) {
        socket.send(JSON.stringify({ type: "video", video: base64 }));
      }
    };

    const handleReady = () => {
      void videoEl.play().catch(() => undefined);
      window.setTimeout(sendCurrentFrame, 120);
    };

    videoEl.addEventListener("loadedmetadata", handleReady);
    videoEl.addEventListener("canplay", handleReady);
    void videoEl.play().catch(() => undefined);

    if (videoTimerRef.current) window.clearInterval(videoTimerRef.current);
    videoTimerRef.current = window.setInterval(sendCurrentFrame, 1000);

    return () => {
      videoEl.removeEventListener("loadedmetadata", handleReady);
      videoEl.removeEventListener("canplay", handleReady);
      if (videoTimerRef.current) {
        window.clearInterval(videoTimerRef.current);
        videoTimerRef.current = null;
      }
    };
  }, [visionSource]);

  const handleMidCallAgentSwitch = (nextAgentId: string) => {
    setSelectedAgent(nextAgentId);
    onAgentChange?.(nextAgentId as AgentId);
    if (
      wsRef.current?.readyState === WebSocket.OPEN &&
      liveMode === "assistant"
    ) {
      wsRef.current.send(
        JSON.stringify({ type: "context_update", activeAgent: nextAgentId })
      );
      const label = AI_AGENTS.find((a) => a.id === nextAgentId)?.shortLabel || nextAgentId;
      appendTranscript("action", `Switched specialist live to ${label}`);
    }
  };

  const playPcmChunk = (base64Audio: string) => {
    const outCtx = outputCtxRef.current;
    if (!outCtx) return;

    if (outCtx.state === "suspended") {
      void outCtx.resume().catch(() => undefined);
    }

    const samples = pcm16Base64ToFloat32(base64Audio);
    if (samples.length === 0) return;

    const buffer = outCtx.createBuffer(1, samples.length, 24000);
    buffer.getChannelData(0).set(samples);

    const source = outCtx.createBufferSource();
    source.buffer = buffer;
    source.connect(outputGainRef.current ?? outCtx.destination);

    const now = outCtx.currentTime;
    // Snappy jitter buffer: 100ms cushion at fresh burst start, gapless afterwards
    const isFreshBurst = activeSourcesRef.current.size === 0;
    const startAt =
      nextStartTimeRef.current < now ? now + 0.1 : nextStartTimeRef.current;
    source.start(startAt);
    nextStartTimeRef.current = startAt + buffer.duration;
    if (isFreshBurst) {
      lastAudioStartAtMsRef.current = performance.now();
    }
    lastAudioEndAtMsRef.current =
      performance.now() + (nextStartTimeRef.current - now) * 1000;

    activeSourcesRef.current.add(source);
    bargeInFramesRef.current = 0;
    setStatus("speaking");
    setLevel(isSpeakerMutedRef.current ? 0 : Math.max(0.28, computeRmsLevel(samples)));

    source.onended = () => {
      activeSourcesRef.current.delete(source);
      if (activeSourcesRef.current.size === 0) {
        lastAudioEndAtMsRef.current = performance.now();
        setStatus((prev) => (prev === "speaking" ? "listening" : prev));
        setLevel(0.05);
      }
    };
  };

  const startSession = async (overrideMode?: LiveMode) => {
    const modeToUse = overrideMode ?? liveMode;
    setErrorMsg(null);
    setInterimText("");
    setStatus("connecting");

    try {
      // Ensure no overlapping browser speechSynthesis plays while Live Voice mic starts
      try {
        window.speechSynthesis?.cancel();
      } catch {
        // Ignore unavailable speechSynthesis
      }

      if (!navigator.mediaDevices?.getUserMedia) {
        throw new Error("Microphone is not supported in this browser.");
      }

      const stream = await navigator.mediaDevices.getUserMedia({
        audio: {
          echoCancellation: true,
          noiseSuppression: true,
          autoGainControl: true,
        },
      });
      mediaStreamRef.current = stream;

      const inputCtx = new AudioContext();
      const outputCtx = new AudioContext({ sampleRate: 24000 });
      await inputCtx.resume().catch(() => undefined);
      await outputCtx.resume().catch(() => undefined);

      const outputGain = outputCtx.createGain();
      outputGain.gain.value = isSpeakerMutedRef.current ? 0 : 1;
      const outputAnalyser = outputCtx.createAnalyser();
      outputAnalyser.fftSize = 64;
      outputAnalyser.smoothingTimeConstant = 0.68;
      outputGain.connect(outputAnalyser);
      outputAnalyser.connect(outputCtx.destination);

      inputCtxRef.current = inputCtx;
      outputCtxRef.current = outputCtx;
      outputGainRef.current = outputGain;
      outputAnalyserRef.current = outputAnalyser;
      nextStartTimeRef.current = outputCtx.currentTime;

      const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
      const ws = new WebSocket(`${proto}//${window.location.host}/api/live`);
      wsRef.current = ws;

      ws.onopen = () => {
        ws.send(
          JSON.stringify({
            type: "init",
            liveMode: modeToUse,
            targetLanguageCode: targetLang,
            thinkingLevel,
            profile,
            weakTopics: weakTopics
              .filter((w) => w.status !== "mastered")
              .slice(0, 8)
              .map((w) => ({
                topic: w.topic,
                subject: w.subject,
                reviewCount: w.reviewCount,
              })),
            contactNames,
            automationNames,
            appNames,
            memoryContext,
            activeAgent: selectedAgent,
            lowDataMode,
            autonomousMode,
            customInstructions,
            customTone,
            activeGem,
            voiceName,
          })
        );
      };

      ws.onmessage = (event) => {
        let msg: {
          type?: string;
          audio?: string;
          role?: "user" | "assistant";
          text?: string;
          status?: string;
          error?: string;
          calls?: LiveToolCall[];
          actionLinks?: ActionLink[];
        };
        try {
          msg = JSON.parse(event.data as string);
        } catch {
          return;
        }

        if (msg.type === "ready") {
          setStatus("listening");
          const source = inputCtx.createMediaStreamSource(stream);
          const inputAnalyser = inputCtx.createAnalyser();
          inputAnalyser.fftSize = 64;
          inputAnalyser.smoothingTimeConstant = 0.72;
          inputAnalyserRef.current = inputAnalyser;
          source.connect(inputAnalyser);

          const processor = inputCtx.createScriptProcessor(2048, 1, 1);
          processorRef.current = processor;

          processor.onaudioprocess = (e) => {
            if (isMutedRef.current) {
              setLevel(0);
              return;
            }
            const socket = wsRef.current;
            if (!socket || socket.readyState !== WebSocket.OPEN) return;
            if (socket.bufferedAmount > 256 * 1024) return;

            const rawSamples = e.inputBuffer.getChannelData(0);
            const rms = computeRmsLevel(rawSamples);
            const isPlayingAudio = activeSourcesRef.current.size > 0;

            if (modeToUse !== "transcribe" && isPlayingAudio) {
              if (strictRef.current) {
                // Strict mode: never interrupt Ankita while she speaks
                return;
              }
              // Gemini Live barge-in: keep streaming AEC-cleaned mic audio continuously
              // so the server detects "stop", "ruko", or new questions at any volume.
              // Also perform fast local cutoff when clear user speech is detected.
              const pastRampGuard =
                performance.now() - lastAudioStartAtMsRef.current > 200;
              if (pastRampGuard && rms > 0.11) {
                bargeInFramesRef.current += 1;
              } else {
                bargeInFramesRef.current = 0;
              }
              if (bargeInFramesRef.current >= 3) {
                interruptAssistant(true);
                setLevel(rms);
              }
            } else {
              bargeInFramesRef.current = 0;
              setLevel(rms);
            }

            const downsampled = downsampleFloat32(
              rawSamples,
              inputCtx.sampleRate,
              16000
            );
            const pcmBase64 = float32ToPcm16Base64(downsampled);
            socket.send(JSON.stringify({ type: "audio", audio: pcmBase64 }));
          };

          source.connect(processor);
          processor.connect(inputCtx.destination);
        } else if (msg.type === "audio" && msg.audio) {
          playPcmChunk(msg.audio);
        } else if (msg.type === "interim_transcript" && typeof msg.text === "string") {
          setInterimText(msg.text);
          if (
            modeToUse !== "transcribe" &&
            !strictRef.current &&
            isVoiceStopCommand(msg.text) &&
            (activeSourcesRef.current.size > 0 || statusRef.current === "speaking")
          ) {
            interruptAssistant(true);
          }
        } else if (msg.type === "transcript" && msg.text && msg.role) {
          if (msg.role === "user") {
            setInterimText("");
            if (
              modeToUse !== "transcribe" &&
              !strictRef.current &&
              isVoiceStopCommand(msg.text)
            ) {
              interruptAssistant(true);
            }
          }
          appendTranscript(msg.role, msg.text, undefined, true);
        } else if (msg.type === "interaction_status") {
          setIsDeepThinking(msg.status === "in_progress");
        } else if (msg.type === "turn_complete") {
          turnSealRef.current = true;
          if (activeSourcesRef.current.size === 0) {
            setStatus((prev) => (prev === "speaking" ? "listening" : prev));
          }
        } else if (msg.type === "interrupted") {
          stopAudioPlayback();
          turnSealRef.current = true;
          setStatus("listening");
        } else if (msg.type === "tool_call" && Array.isArray(msg.calls)) {
          void (async () => {
            const responses = await Promise.all(
              msg.calls!.map(async (call) => {
                const result = await onExecuteToolRef.current(call);
                appendTranscript("action", result.summary, result.actionLinks);
                return {
                  id: call.id,
                  name: call.name,
                  response: result.response,
                };
              })
            );
            if (wsRef.current?.readyState === WebSocket.OPEN) {
              wsRef.current.send(
                JSON.stringify({ type: "tool_response", responses })
              );
            }
          })();
        } else if (msg.type === "server_action" && msg.text) {
          appendTranscript("action", msg.text, msg.actionLinks);
        } else if (msg.type === "error") {
          setErrorMsg(msg.error || "Voice connection interrupted.");
          setStatus("error");
          cleanup();
        } else if (msg.type === "closed") {
          setStatus((prev) => (prev === "error" ? "error" : "idle"));
        }
      };

      ws.onerror = () => {
        setErrorMsg(
          "Could not open live voice connection. Please check your internet and try again."
        );
        setStatus("error");
        cleanup();
      };

      ws.onclose = () => {
        setStatus((prev) => (prev === "error" ? "error" : "idle"));
      };
    } catch (err) {
      const msg = getFriendlyMicErrorMessage(err);
      setErrorMsg(msg);
      setStatus("error");
      cleanup();
    }
  };

  const endSession = () => {
    cleanup();
    setStatus("idle");
  };

  const handleSendQuickText = (e: React.FormEvent) => {
    e.preventDefault();
    const clean = typedText.trim();
    if (!clean) return;
    if (isVoiceStopCommand(clean)) {
      interruptAssistant(true);
      appendTranscript("user", clean);
      setTypedText("");
      return;
    }
    if (wsRef.current?.readyState !== WebSocket.OPEN) return;
    if (activeSourcesRef.current.size > 0 || statusRef.current === "speaking") {
      interruptAssistant(false);
    }
    wsRef.current.send(JSON.stringify({ type: "text", text: clean }));
    appendTranscript("user", clean);
    setTypedText("");
  };

  const handleCopyTranscript = async () => {
    const text = transcript
      .filter((t) => t.role !== "action")
      .map((t) =>
        liveMode === "transcribe" ? t.text : `${t.role === "user" ? "You" : "Ankita"}: ${t.text}`
      )
      .join("\n\n");
    if (!text) return;
    try {
      await navigator.clipboard.writeText(text);
      setCopiedTranscript(true);
      window.setTimeout(() => setCopiedTranscript(false), 1600);
    } catch {
      // Ignore clipboard failure
    }
  };

  const handleDownloadTranscript = () => {
    const text = transcript
      .map((t) => `${t.role.toUpperCase()}: ${t.text}`)
      .join("\n\n");
    if (!text) return;
    const blob = new Blob([text], { type: "text/plain;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `ankita-voice-${new Date().toISOString().slice(0, 10)}.txt`;
    a.click();
    URL.revokeObjectURL(url);
  };

  const handleDownloadCompanionApk = async () => {
    if (downloadingApk || checkingApk) return;
    setCompanionDownloadError(null);

    if (!apkStatus?.available || !apkStatus.verified) {
      setCheckingApk(true);
      try {
        const latest = await fetchCompanionApkStatus({ forceRefresh: true });
        setApkStatus(latest);
        if (!latest.available || !latest.verified) {
          setCompanionDownloadError(
            latest.error ||
              "Verified Android APK is not available yet. Run the GitHub Actions build first."
          );
          return;
        }
      } finally {
        setCheckingApk(false);
      }
    }

    setDownloadingApk(true);
    try {
      const result = await downloadCompanionApk();
      if (!result.ok) {
        setCompanionDownloadError(result.error);
      }
    } finally {
      setDownloadingApk(false);
    }
  };

  const handleDownloadCompanionZip = async () => {
    if (downloadingCompanion) return;
    setCompanionDownloadError(null);
    setDownloadingCompanion(true);
    try {
      const result = await downloadCompanionZip();
      if (!result.ok) {
        setCompanionDownloadError(result.error);
      }
    } finally {
      setDownloadingCompanion(false);
    }
  };

  const handleSendAllDictationToChat = () => {
    const text = transcript
      .filter((t) => t.role === "user")
      .map((t) => t.text)
      .join(" ")
      .trim();
    if (!text || !onSendDictationToChat) return;
    cleanup();
    onSendDictationToChat(text);
    onClose();
  };

  const handleClose = () => {
    cleanup();
    if (transcript.length > 0 && liveMode !== "transcribe") {
      onSaveTranscript(transcript);
    }
    onClose();
  };

  const isConnected = status === "listening" || status === "speaking";
  const statusLabel =
    status === "connecting"
      ? "Connecting to Ankita..."
      : isDeepThinking && status !== "speaking"
      ? "Thinking deeply in background..."
      : status === "speaking"
      ? liveMode === "translate"
        ? "Translating live — speak anytime"
        : strictNoInterrupt
        ? "Ankita is speaking (tap orb to stop)"
        : "Speaking — say 'stop' or ask anytime"
      : status === "listening"
      ? isMuted
        ? "Microphone muted"
        : liveMode === "transcribe"
        ? "Dictating — speak freely in any language"
        : liveMode === "translate"
        ? `Live interpreter → ${
            TRANSLATE_LANGUAGES.find((l) => l.code === targetLang)?.label || targetLang
          }`
        : "Listening — speak in English, Hindi, or Hinglish"
      : status === "error"
      ? "Connection paused"
      : liveMode === "transcribe"
      ? "Start live speech-to-text dictation"
      : liveMode === "translate"
      ? "Start real-time speech translation"
      : "Tap Start to talk live with Ankita";

  const orbVisualState =
    status === "error"
      ? "idle"
      : isDeepThinking && status !== "speaking"
      ? "thinking"
      : status;

  return (
    <div
      className="fixed inset-0 z-50 flex flex-col bg-[#F6F7F9] dark:bg-[#0D1117]"
      role="dialog"
      aria-modal="true"
      aria-labelledby="voice-agent-title"
    >
      {/* Top Bar */}
      <div className="flex h-[56px] shrink-0 items-center justify-between gap-2 border-b border-[#DDE2E8] bg-white px-3 dark:border-[#283140] dark:bg-[#151B23] sm:px-6">
        <div className="flex min-w-0 items-center gap-2">
          <h2
            id="voice-agent-title"
            className="truncate font-display text-base font-semibold text-[#141923] dark:text-[#E8EEF5] sm:text-lg"
          >
            Voice Studio
          </h2>
          {transcript.length > 0 && (
            <div className="hidden items-center gap-1 sm:flex">
              <button
                type="button"
                onClick={() => void handleCopyTranscript()}
                title="Copy transcript"
                className="inline-flex h-8 w-8 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
              >
                {copiedTranscript ? (
                  <Check className="h-3.5 w-3.5 text-emerald-600" />
                ) : (
                  <Copy className="h-3.5 w-3.5" />
                )}
              </button>
              <button
                type="button"
                onClick={handleDownloadTranscript}
                title="Download transcript"
                className="inline-flex h-8 w-8 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
              >
                <Download className="h-3.5 w-3.5" />
              </button>
            </div>
          )}
        </div>

        <div className="flex items-center gap-1.5 sm:gap-2">
          {!isConnected && status !== "connecting" && liveMode !== "transcribe" && (
            <select
              value={voiceName}
              onChange={(e) => {
                setVoiceName(e.target.value);
                onVoiceNameChange?.(e.target.value);
              }}
              aria-label="Choose Ankita's voice"
              className="min-h-[36px] max-w-[140px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 text-xs font-medium text-[#141923] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
            >
              {voiceOptions.map((v) => (
                <option key={v.id} value={v.id}>
                  {v.label}
                </option>
              ))}
            </select>
          )}
          {isConnected && liveMode === "assistant" && (
            <select
              value={selectedAgent}
              onChange={(e) => handleMidCallAgentSwitch(e.target.value)}
              aria-label="Switch specialist agent mid-call"
              className="min-h-[36px] rounded-xl border border-[#0F5C6E]/40 bg-[#E6F2F4] px-2.5 text-xs font-medium text-[#0F5C6E] focus:outline-none dark:border-[#38A3B8]/50 dark:bg-[#132C34] dark:text-[#38A3B8]"
            >
              {AI_AGENTS.map((a) => (
                <option key={a.id} value={a.id}>
                  {a.shortLabel}
                </option>
              ))}
            </select>
          )}
          <button
            type="button"
            onClick={handleClose}
            aria-label="Close voice panel"
            className="flex h-9 w-9 items-center justify-center rounded-xl text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
          >
            <X className="h-5 w-5" />
          </button>
        </div>
      </div>

      {/* Mode Switcher & Setup Strip */}
      <div className="shrink-0 border-b border-[#DDE2E8] bg-white/80 px-3 py-2 dark:border-[#283140] dark:bg-[#151B23]/80 sm:px-6">
        <div className="mx-auto flex max-w-2xl flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-0.5 dark:border-[#283140] dark:bg-[#0D1117]">
            {(
              [
                { id: "assistant", label: "Live AI", icon: Phone },
                { id: "translate", label: "Translate", icon: Languages },
                { id: "transcribe", label: "Dictate", icon: Mic },
              ] as const
            ).map((m) => {
              const Icon = m.icon;
              const active = liveMode === m.id;
              return (
                <button
                  key={m.id}
                  type="button"
                  disabled={isConnected || status === "connecting"}
                  onClick={() => setLiveMode(m.id)}
                  className={`inline-flex min-h-[30px] items-center gap-1.5 rounded-lg px-2.5 text-xs font-medium transition-colors disabled:opacity-60 ${
                    active
                      ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                      : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
                  }`}
                >
                  <Icon className="h-3.5 w-3.5" />
                  <span>{m.label}</span>
                </button>
              );
            })}
          </div>

          <div className="flex flex-wrap items-center gap-2 text-xs">
            {liveMode === "translate" && (
              <select
                value={targetLang}
                disabled={isConnected || status === "connecting"}
                onChange={(e) => setTargetLang(e.target.value)}
                aria-label="Target translation language"
                className="min-h-[32px] rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2 text-xs font-medium text-[#141923] disabled:opacity-60 dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              >
                {TRANSLATE_LANGUAGES.map((lang) => (
                  <option key={lang.code} value={lang.code}>
                    To: {lang.label}
                  </option>
                ))}
              </select>
            )}

            {liveMode === "assistant" && (
              <>
                <select
                  value={thinkingLevel}
                  disabled={isConnected || status === "connecting"}
                  onChange={(e) =>
                    setThinkingLevel(e.target.value as LiveThinkingOption)
                  }
                  aria-label="Live reasoning depth"
                  className="min-h-[32px] rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2 text-xs font-medium text-[#141923] disabled:opacity-60 dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                >
                  <option value="minimal">Speed: Instant</option>
                  <option value="low">Thinking: Light</option>
                  <option value="medium">Thinking: Balanced</option>
                  <option value="high">Thinking: Deep</option>
                </select>

                <button
                  type="button"
                  onClick={() => {
                    setStrictNoInterrupt((prev) => {
                      const next = !prev;
                      onStrictToggle?.(next);
                      return next;
                    });
                  }}
                  title={
                    strictNoInterrupt
                      ? "Strict mode ON: Ankita finishes speaking without interruption"
                      : "Gemini Live barge-in ON: Say 'stop' or speak anytime to interrupt"
                  }
                  className={`inline-flex min-h-[32px] items-center gap-1 rounded-lg border px-2 text-xs font-medium transition-colors ${
                    strictNoInterrupt
                      ? "border-amber-400/70 bg-amber-50 text-amber-800 dark:border-amber-700 dark:bg-amber-950/40 dark:text-amber-300"
                      : "border-[#0F5C6E]/40 bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#38A3B8]/50 dark:bg-[#132C34] dark:text-[#38A3B8]"
                  }`}
                >
                  <Shield className="h-3.5 w-3.5" />
                  <span>{strictNoInterrupt ? "No Cutoff" : "Interrupt ON"}</span>
                </button>
              </>
            )}
          </div>
        </div>
      </div>

      {/* Center Stage */}
      <div className="flex min-h-0 flex-1 flex-col items-center overflow-hidden px-4 py-4 sm:px-6">
        <div className="relative flex w-full max-w-2xl flex-col items-center">
          {/* Live camera / screen mini preview when active */}
          {visionSource !== "none" && (
            <div className="absolute right-0 top-0 z-10 overflow-hidden rounded-xl border border-[#22D3EE]/60 bg-black shadow-lg">
              <div className="relative">
                <video
                  ref={videoElRef}
                  autoPlay
                  muted
                  playsInline
                  className="h-28 w-40 object-cover sm:h-32 sm:w-48"
                />
                <div className="pointer-events-none absolute left-1.5 top-1.5 flex items-center gap-1 rounded bg-black/70 px-1.5 py-0.5 text-[9px] font-semibold uppercase tracking-wide text-[#22D3EE]">
                  <span className="h-1.5 w-1.5 rounded-full bg-rose-500" />
                  <span>{visionSource === "screen" ? "LIVE SCREEN" : "LIVE CAM"}</span>
                </div>
                {lastScreenAction &&
                  typeof lastScreenAction.x === "number" &&
                  typeof lastScreenAction.y === "number" &&
                  Date.now() - lastScreenAction.at < 4000 && (
                    <span
                      style={{
                        left: `${Math.round(lastScreenAction.x * 100)}%`,
                        top: `${Math.round(lastScreenAction.y * 100)}%`,
                      }}
                      className="pointer-events-none absolute h-5 w-5 -translate-x-1/2 -translate-y-1/2 rounded-full border-2 border-[#22D3EE] bg-[#22D3EE]/30 shadow-[0_0_10px_#22D3EE]"
                    />
                  )}
              </div>
              <div className="absolute bottom-1 right-1 flex items-center gap-1">
                <button
                  type="button"
                  onClick={() => {
                    const videoEl = videoElRef.current;
                    const socket = wsRef.current;
                    if (!videoEl || !socket || socket.readyState !== WebSocket.OPEN || !videoEl.videoWidth) return;
                    const canvas = videoCanvasRef.current ?? document.createElement("canvas");
                    videoCanvasRef.current = canvas;
                    const maxDim = 1024;
                    const scale = Math.min(1, maxDim / Math.max(videoEl.videoWidth, videoEl.videoHeight));
                    canvas.width = Math.max(1, Math.round(videoEl.videoWidth * scale));
                    canvas.height = Math.max(1, Math.round(videoEl.videoHeight * scale));
                    const ctx = canvas.getContext("2d");
                    if (!ctx) return;
                    ctx.drawImage(videoEl, 0, 0, canvas.width, canvas.height);
                    const base64 = canvas.toDataURL("image/jpeg", 0.78).split(",")[1];
                    if (base64) {
                      socket.send(JSON.stringify({ type: "video", video: base64 }));
                      socket.send(
                        JSON.stringify({
                          type: "text",
                          text: "Look carefully at the screen frame I just shared and describe briefly what actions or items are visible.",
                        })
                      );
                    }
                  }}
                  title="Send crisp snapshot now"
                  className="flex h-6 w-6 items-center justify-center rounded-md bg-black/70 text-[#22D3EE] hover:bg-black/90"
                >
                  <Scan className="h-3 w-3" />
                </button>
                {visionSource === "camera" && (
                  <button
                    type="button"
                    onClick={() =>
                      void startVisionStream(
                        "camera",
                        facingMode === "environment" ? "user" : "environment"
                      )
                    }
                    title="Flip camera"
                    className="flex h-6 w-6 items-center justify-center rounded-md bg-black/65 text-white hover:bg-black/85"
                  >
                    <RefreshCw className="h-3 w-3" />
                  </button>
                )}
                <button
                  type="button"
                  onClick={stopVision}
                  title="Stop sharing vision"
                  className="flex h-6 w-6 items-center justify-center rounded-md bg-red-600/85 text-white hover:bg-red-700"
                >
                  <X className="h-3 w-3" />
                </button>
              </div>
            </div>
          )}

          {/* Flagship Animated AI Assistant Orb (tap while speaking to interrupt instantly) */}
          <div className="flex flex-col items-center">
            <button
              type="button"
              onClick={() => {
                if (status === "speaking" && liveMode !== "transcribe") {
                  interruptAssistant(true);
                }
              }}
              aria-label={
                status === "speaking" && liveMode !== "transcribe"
                  ? "Tap to stop Ankita speaking"
                  : "Ankita voice orb"
              }
              title={
                status === "speaking" && liveMode !== "transcribe"
                  ? "Tap to interrupt Ankita"
                  : undefined
              }
              className={`rounded-full focus:outline-none ${
                status === "speaking" && liveMode !== "transcribe"
                  ? "cursor-pointer active:scale-95 transition-transform"
                  : "cursor-default"
              }`}
            >
              <AnkitaOrb
                state={orbVisualState}
                level={isMuted && status === "listening" ? 0 : level}
                size="xl"
                inputAnalyserRef={isMuted ? undefined : inputAnalyserRef}
                outputAnalyserRef={isSpeakerMuted ? undefined : outputAnalyserRef}
                showSpectrumBar
              />
            </button>
          </div>

          <p className="mt-3 text-center text-sm font-medium text-[#141923] dark:text-[#E8EEF5]">
            {statusLabel}
          </p>
          <p className="mt-0.5 text-center text-xs text-[#525C6E] dark:text-[#93A0B4]">
            {liveMode === "assistant"
              ? "Share screen live and say: scroll down, tap Search, write..., swipe, back, or home."
              : liveMode === "translate"
              ? "Speak naturally — Ankita translates your speech out loud in real time."
              : "High-accuracy live captions appear below; tap Send to Chat when done."}
          </p>

          {liveMode === "assistant" && bridgePairCode && (
            <div className="mt-2 w-full max-w-xl rounded-xl border border-[#DDE2E8] bg-white px-3 py-2.5 text-[11px] dark:border-[#1E2940] dark:bg-[#0B101B]">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="inline-flex items-center gap-1.5 font-medium text-[#141923] dark:text-[#EDF2FA]">
                  <span
                    className={`h-2 w-2 rounded-full ${
                      bridgeOnline ? "bg-emerald-500" : "bg-amber-400"
                    }`}
                  />
                  <Smartphone className="h-3.5 w-3.5 text-[#0F5C6E] dark:text-[#22D3EE]" />
                  <span>
                    {bridgeOnline ? "Android Live Control Ready" : "Web Control Active · Pair Android"}
                  </span>
                </span>
                <div className="flex items-center gap-1.5">
                  {apkStatus?.available &&
                  apkStatus.verified &&
                  apkStatus.packageId === apkStatus.expectedPackageId ? (
                    <button
                      type="button"
                      onClick={handleDownloadCompanionApk}
                      disabled={downloadingApk}
                      title={`Verified APK · ${apkStatus.packageId} · ${(
                        apkStatus.sizeBytes /
                        (1024 * 1024)
                      ).toFixed(1)} MB`}
                      className="inline-flex items-center gap-1 rounded-md bg-emerald-600/15 px-1.5 py-0.5 text-[10px] font-semibold text-emerald-700 hover:bg-emerald-600/25 disabled:opacity-60 dark:bg-emerald-500/20 dark:text-emerald-300 dark:hover:bg-emerald-500/30"
                    >
                      {downloadingApk ? (
                        <RefreshCw className="h-2.5 w-2.5 animate-spin" />
                      ) : (
                        <Download className="h-2.5 w-2.5" />
                      )}
                      <span>{downloadingApk ? "Downloading..." : "Download APK"}</span>
                    </button>
                  ) : (
                    <button
                      type="button"
                      onClick={handleDownloadCompanionApk}
                      disabled={checkingApk || downloadingApk}
                      className="inline-flex items-center gap-1 rounded-md bg-amber-500/15 px-1.5 py-0.5 text-[10px] font-semibold text-amber-800 hover:bg-amber-500/25 disabled:opacity-60 dark:bg-amber-500/20 dark:text-amber-300 dark:hover:bg-amber-500/30"
                    >
                      {checkingApk ? (
                        <RefreshCw className="h-2.5 w-2.5 animate-spin" />
                      ) : (
                        <Download className="h-2.5 w-2.5" />
                      )}
                      <span>{checkingApk ? "Verifying APK..." : "APK Status"}</span>
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={handleDownloadCompanionZip}
                    disabled={downloadingCompanion}
                    title="Download Android source project ZIP for GitHub Actions build"
                    className="inline-flex items-center gap-1 rounded-md border border-[#DDE2E8] px-1.5 py-0.5 text-[10px] font-medium text-[#525C6E] hover:text-[#141923] disabled:opacity-60 dark:border-[#1E2940] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                  >
                    {downloadingCompanion ? (
                      <RefreshCw className="h-2.5 w-2.5 animate-spin" />
                    ) : (
                      <Download className="h-2.5 w-2.5" />
                    )}
                    <span>{downloadingCompanion ? "Checking..." : "Source (.zip)"}</span>
                  </button>
                </div>
              </div>

              <div className="mt-2 grid gap-1.5 sm:grid-cols-[minmax(0,1fr)_auto]">
                {pairUrl && (
                  <div className="flex min-w-0 items-center justify-between gap-2 rounded-lg border border-[#E5E9F0] bg-[#F6F7F9] px-2.5 py-1.5 dark:border-[#1E2940] dark:bg-[#060912]">
                    <div className="flex min-w-0 items-center gap-1.5">
                      <span className="shrink-0 text-[10px] font-medium uppercase tracking-wide text-[#525C6E] dark:text-[#94A3B8]">
                        URL
                      </span>
                      <span
                        title={pairUrl}
                        className="truncate font-mono text-[11px] font-semibold text-[#0F5C6E] dark:text-[#22D3EE]"
                      >
                        {pairUrl}
                      </span>
                    </div>
                    <button
                      type="button"
                      onClick={() => handleCopyPairField("url")}
                      aria-label="Copy pairing URL"
                      className="inline-flex shrink-0 items-center gap-1 rounded-md border border-[#DDE2E8] bg-white px-1.5 py-0.5 text-[10px] font-medium text-[#525C6E] hover:text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                    >
                      {copiedPairField === "url" ? (
                        <Check className="h-2.5 w-2.5 text-emerald-500" />
                      ) : (
                        <Copy className="h-2.5 w-2.5" />
                      )}
                      <span>{copiedPairField === "url" ? "Copied" : "Copy"}</span>
                    </button>
                  </div>
                )}

                <div className="flex items-center justify-between gap-2 rounded-lg border border-[#E5E9F0] bg-[#F6F7F9] px-2.5 py-1.5 dark:border-[#1E2940] dark:bg-[#060912]">
                  <div className="flex items-center gap-1.5">
                    <span className="shrink-0 text-[10px] font-medium uppercase tracking-wide text-[#525C6E] dark:text-[#94A3B8]">
                      Code
                    </span>
                    <span className="font-mono text-[11px] font-semibold text-[#0F5C6E] dark:text-[#22D3EE]">
                      {bridgePairCode}
                    </span>
                  </div>
                  <button
                    type="button"
                    onClick={() => handleCopyPairField("code")}
                    aria-label="Copy pairing code"
                    className="inline-flex shrink-0 items-center gap-1 rounded-md border border-[#DDE2E8] bg-white px-1.5 py-0.5 text-[10px] font-medium text-[#525C6E] hover:text-[#141923] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                  >
                    {copiedPairField === "code" ? (
                      <Check className="h-2.5 w-2.5 text-emerald-500" />
                    ) : (
                      <Copy className="h-2.5 w-2.5" />
                    )}
                    <span>{copiedPairField === "code" ? "Copied" : "Copy"}</span>
                  </button>
                </div>
              </div>

              {isPreviewPairHost && (
                <p className="mt-1.5 text-[10px] leading-snug text-amber-700 dark:text-amber-300/90">
                  Preview URLs redirect Android clients to login. Use Direct Phone Mode (127.0.0.1:8765) in Chrome on the same device, or a published public URL for remote pairing.
                </p>
              )}
            </div>
          )}

          {apkStatus?.available &&
            apkStatus.verified &&
            apkStatus.packageId === apkStatus.expectedPackageId &&
            !companionDownloadError && (
              <p className="mt-1.5 text-center text-[10px] text-emerald-700 dark:text-emerald-300">
                Verified installable APK ready · {apkStatus.packageId} ·{" "}
                {(apkStatus.sizeBytes / (1024 * 1024)).toFixed(1)} MB
              </p>
            )}

          {companionDownloadError && (
            <div className="mt-2 w-full rounded-xl border border-rose-300 bg-rose-50 px-3 py-2 text-center text-[11px] text-rose-800 dark:border-rose-800 dark:bg-rose-950/40 dark:text-rose-200">
              <p>{companionDownloadError}</p>
              {apkStatus?.runUrl && (
                <a
                  href={apkStatus.runUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="mt-1 inline-flex items-center gap-1 font-semibold underline"
                >
                  <span>Open GitHub Actions run</span>
                  <ExternalLink className="h-3 w-3" />
                </a>
              )}
            </div>
          )}

          {errorMsg && (
            <div className="mt-2.5 w-full rounded-xl border border-amber-300 bg-amber-50 px-4 py-2 text-center text-xs text-amber-800 dark:border-amber-800 dark:bg-amber-950/40 dark:text-amber-300">
              {errorMsg}
            </div>
          )}
        </div>

        {/* Live Transcript & Actions Feed */}
        <div className="mt-4 min-h-0 w-full max-w-2xl flex-1 overflow-y-auto rounded-2xl border border-[#DDE2E8] bg-white p-4 subtle-scroll dark:border-[#283140] dark:bg-[#151B23]">
          {transcript.length === 0 && !interimText ? (
            <div className="flex h-full flex-col items-center justify-center text-center">
              <p className="text-sm font-medium text-[#141923] dark:text-[#E8EEF5]">
                {liveMode === "transcribe"
                  ? "Live dictation appears here"
                  : liveMode === "translate"
                  ? "Live translation subtitles appear here"
                  : "Live subtitles appear here"}
              </p>
              <p className="mt-1 max-w-sm text-xs text-[#525C6E] dark:text-[#93A0B4]">
                {liveMode === "transcribe"
                  ? "Speak continuously in English, Hindi, or Hinglish, then copy or send straight to Chat."
                  : "Everything spoken, live tool actions, and web search sources are captured automatically."}
              </p>
            </div>
          ) : (
            <div className="space-y-3">
              {transcript.map((item) => (
                <div
                  key={item.id}
                  className={
                    item.role === "user"
                      ? "flex flex-col items-end"
                      : item.role === "action"
                      ? "flex flex-col items-center"
                      : "flex flex-col items-start"
                  }
                >
                  {item.role === "action" ? (
                    <div className="w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 py-2 text-xs text-[#0F5C6E] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#38A3B8]">
                      <p className="font-medium">{item.text}</p>
                      {item.actionLinks?.map((link) => {
                        const isExternal = link.external !== false;
                        return (
                          <a
                            key={`${link.url}-${link.label}`}
                            href={link.url}
                            target={isExternal ? "_blank" : undefined}
                            rel={isExternal ? "noopener noreferrer" : undefined}
                            className="mt-1.5 mr-3 inline-flex items-center gap-1 font-semibold underline underline-offset-2"
                          >
                            <span>{link.label}</span>
                            {isExternal && <ExternalLink className="h-3 w-3" />}
                          </a>
                        );
                      })}
                    </div>
                  ) : (
                    <div
                      className={`max-w-[85%] rounded-2xl px-3.5 py-2 text-sm ${
                        item.role === "user"
                          ? "bg-[#0F5C6E] text-white dark:bg-[#1E6A7C]"
                          : "border border-[#DDE2E8] bg-[#F6F7F9] text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                      }`}
                    >
                      <span className="mb-0.5 block text-[11px] opacity-75">
                        {item.role === "user"
                          ? profile.name.trim() || "You"
                          : liveMode === "translate"
                          ? "Translation"
                          : "Ankita"}
                      </span>
                      <p>{item.text}</p>
                    </div>
                  )}
                </div>
              ))}
              {interimText && (
                <div className="flex flex-col items-end">
                  <div className="max-w-[85%] rounded-2xl border border-dashed border-[#0F5C6E]/40 bg-[#E6F2F4]/50 px-3.5 py-2 text-sm italic text-[#0F5C6E] dark:border-[#38A3B8]/40 dark:bg-[#132C34]/50 dark:text-[#BCECF5]">
                    {interimText}
                  </div>
                </div>
              )}
              <div ref={transcriptEndRef} />
            </div>
          )}
        </div>
      </div>

      {/* Bottom Controls Bar */}
      <div className="shrink-0 border-t border-[#DDE2E8] bg-white px-4 py-3 pb-safe dark:border-[#283140] dark:bg-[#151B23] sm:px-6">
        <div className="mx-auto flex max-w-2xl flex-col gap-2.5">
          {isConnected && liveMode === "assistant" && (() => {
            const lastAssistant = [...transcript]
              .reverse()
              .find((item) => item.role === "assistant" && item.text.trim().length > 8);
            const lastUser = [...transcript]
              .reverse()
              .find((item) => item.role === "user");
            const suggested =
              lastAssistant && status === "listening" && !typedText.trim()
                ? inferNextPrompt(lastAssistant.text, lastUser?.text || "")
                : null;

            return (
              <div className="flex flex-col gap-2">
                {suggested && (
                  <button
                    type="button"
                    onClick={() => {
                      setTypedText(suggested);
                      const el = quickInputRef.current;
                      if (el) {
                        el.value = suggested;
                        el.focus();
                        el.setSelectionRange(suggested.length, suggested.length);
                      }
                    }}
                    className="flex w-full items-center gap-2 rounded-xl border border-[#0F5C6E]/30 bg-[#E6F2F4]/55 px-3 py-2 text-left text-xs font-medium text-[#0F5C6E] transition-colors hover:border-[#0F5C6E]/65 active:scale-[0.99] dark:border-[#38A3B8]/35 dark:bg-[#132C34]/60 dark:text-[#BCECF5]"
                  >
                    <Sparkles className="h-3.5 w-3.5 shrink-0 text-[#0F5C6E] dark:text-[#6EE7F0]" />
                    <span className="min-w-0 flex-1 truncate">{suggested}</span>
                    <span className="shrink-0 text-[11px] opacity-75">Tap to type</span>
                  </button>
                )}
                <form onSubmit={handleSendQuickText} className="flex items-center gap-2">
                  <input
                    ref={quickInputRef}
                    type="text"
                    value={typedText}
                    onChange={(e) => setTypedText(e.target.value)}
                    placeholder="Or type a message while talking..."
                    className="min-h-[42px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                  />
                  <button
                    type="submit"
                    disabled={!typedText.trim()}
                    aria-label="Send text to live voice session"
                    className="flex h-[42px] w-[42px] shrink-0 items-center justify-center rounded-xl bg-[#0F5C6E] text-white disabled:opacity-40 dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  >
                    <Send className="h-4 w-4" />
                  </button>
                </form>
              </div>
            );
          })()}

          {liveMode === "transcribe" &&
            onSendDictationToChat &&
            transcript.some((t) => t.role === "user") && (
              <div className="flex justify-center gap-2">
                <button
                  type="button"
                  onClick={() => void handleCopyTranscript()}
                  className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-4 text-xs font-medium text-[#141923] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                >
                  {copiedTranscript ? <Check className="h-3.5 w-3.5 text-emerald-600" /> : <Copy className="h-3.5 w-3.5" />}
                  <span>{copiedTranscript ? "Copied" : "Copy Text"}</span>
                </button>
                <button
                  type="button"
                  onClick={handleSendAllDictationToChat}
                  className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-4 text-xs font-medium text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                >
                  <Send className="h-3.5 w-3.5" />
                  <span>Send to Chat</span>
                </button>
              </div>
            )}

          <div className="flex flex-wrap items-center justify-center gap-2.5">
            {isConnected ? (
              <>
                {status === "speaking" && liveMode !== "transcribe" && (
                  <button
                    type="button"
                    onClick={() => interruptAssistant(true)}
                    aria-label="Stop Ankita speaking"
                    className="inline-flex min-h-[46px] items-center gap-1.5 rounded-2xl border border-[#0F5C6E]/40 bg-[#E6F2F4] px-4 text-sm font-semibold text-[#0F5C6E] transition-colors hover:bg-[#D5EBEF] active:scale-95 dark:border-[#38A3B8]/50 dark:bg-[#132C34] dark:text-[#38A3B8] dark:hover:bg-[#193A45]"
                  >
                    <Square className="h-3.5 w-3.5 fill-current" />
                    <span>Stop</span>
                  </button>
                )}

                <button
                  type="button"
                  onClick={() => setIsMuted((m) => !m)}
                  className={`inline-flex min-h-[46px] items-center gap-1.5 rounded-2xl border px-4 text-sm font-medium transition-colors ${
                    isMuted
                      ? "border-amber-400 bg-amber-50 text-amber-800 dark:border-amber-700 dark:bg-amber-950/40 dark:text-amber-300"
                      : "border-[#DDE2E8] bg-[#F6F7F9] text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                  }`}
                >
                  {isMuted ? <MicOff className="h-4 w-4" /> : <Mic className="h-4 w-4" />}
                  <span>{isMuted ? "Unmute" : "Mute"}</span>
                </button>

                {liveMode !== "transcribe" && (
                  <button
                    type="button"
                    onClick={() => setIsSpeakerMuted((m) => !m)}
                    title={isSpeakerMuted ? "Unmute speaker" : "Mute speaker"}
                    aria-label={isSpeakerMuted ? "Unmute speaker" : "Mute speaker"}
                    className={`inline-flex h-[46px] w-[46px] items-center justify-center rounded-2xl border transition-colors ${
                      isSpeakerMuted
                        ? "border-amber-400 bg-amber-50 text-amber-800 dark:border-amber-700 dark:bg-amber-950/40 dark:text-amber-300"
                        : "border-[#DDE2E8] bg-[#F6F7F9] text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                    }`}
                  >
                    {isSpeakerMuted ? <VolumeX className="h-4 w-4" /> : <Volume2 className="h-4 w-4" />}
                  </button>
                )}

                {liveMode === "assistant" && (
                  <>
                    <button
                      type="button"
                      onClick={() => void startVisionStream("camera")}
                      title={visionSource === "camera" ? "Turn off camera" : "Share live camera"}
                      aria-label={visionSource === "camera" ? "Stop camera" : "Start camera"}
                      className={`inline-flex h-[46px] w-[46px] items-center justify-center rounded-2xl border transition-colors ${
                        visionSource === "camera"
                          ? "border-[#0F5C6E] bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#38A3B8] dark:bg-[#132C34] dark:text-[#38A3B8]"
                          : "border-[#DDE2E8] bg-[#F6F7F9] text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                      }`}
                    >
                      {visionSource === "camera" ? <CameraOff className="h-4 w-4" /> : <Camera className="h-4 w-4" />}
                    </button>

                    <button
                      type="button"
                      onClick={() => void startVisionStream("screen")}
                      title={visionSource === "screen" ? "Stop screen share" : "Share screen live"}
                      aria-label={visionSource === "screen" ? "Stop screen share" : "Start screen share"}
                      className={`hidden h-[46px] w-[46px] items-center justify-center rounded-2xl border transition-colors sm:inline-flex ${
                        visionSource === "screen"
                          ? "border-[#0F5C6E] bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#38A3B8] dark:bg-[#132C34] dark:text-[#38A3B8]"
                          : "border-[#DDE2E8] bg-[#F6F7F9] text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                      }`}
                    >
                      {visionSource === "screen" ? <MonitorOff className="h-4 w-4" /> : <Monitor className="h-4 w-4" />}
                    </button>
                  </>
                )}

                <button
                  type="button"
                  onClick={endSession}
                  className="inline-flex min-h-[46px] items-center gap-2 rounded-2xl bg-red-600 px-5 text-sm font-medium text-white hover:bg-red-700"
                >
                  <PhoneOff className="h-4 w-4" />
                  <span>End</span>
                </button>
              </>
            ) : (
              <button
                type="button"
                disabled={status === "connecting"}
                onClick={() => void startSession()}
                className="inline-flex min-h-[48px] items-center gap-2 rounded-2xl bg-[#0F5C6E] px-8 text-sm font-medium text-white transition-colors hover:bg-[#0B4654] disabled:opacity-60 dark:bg-[#38A3B8] dark:text-[#0B1117]"
              >
                {liveMode === "transcribe" ? (
                  <Mic className="h-4 w-4" />
                ) : liveMode === "translate" ? (
                  <Languages className="h-4 w-4" />
                ) : (
                  <Phone className="h-4 w-4" />
                )}
                <span>
                  {status === "connecting"
                    ? "Connecting..."
                    : liveMode === "transcribe"
                    ? "Start Dictation"
                    : liveMode === "translate"
                    ? "Start Translator"
                    : "Start Voice Chat"}
                </span>
              </button>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
