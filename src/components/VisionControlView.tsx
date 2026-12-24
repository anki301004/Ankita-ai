import React, { useEffect, useRef, useState } from "react";
import {
  AlertTriangle,
  Camera,
  Copy,
  Eye,
  Loader2,
  Monitor,
  ScanText,
  ShieldAlert,
  Square,
  Upload,
} from "lucide-react";
import { apiFetch } from "../lib/api";

interface VisionElement {
  label: string;
  kind: string;
  region: string;
  purpose: string;
}

interface VisionAnalysisResult {
  summary: string;
  ocrText: string;
  detectedElements: VisionElement[];
  suggestedActions: string[];
  containsSensitiveData: boolean;
  sensitiveNote: string;
}

interface VisionControlViewProps {
  screenPermissionAllowed: boolean;
  onLogAction: (tool: string, input: string, output: string, status: "ok" | "error" | "blocked") => void;
  onNotify: (msg: string) => void;
  onAskChat: (prompt: string) => void;
  emergencyStopSignal: number;
}

export function VisionControlView({
  screenPermissionAllowed,
  onLogAction,
  onNotify,
  onAskChat,
  emergencyStopSignal,
}: VisionControlViewProps) {
  const [mode, setMode] = useState<"general" | "ocr" | "ui_elements" | "solve">("general");
  const [prompt, setPrompt] = useState("");
  const [previewUrl, setPreviewUrl] = useState<string | null>(null);
  const [imageBase64, setImageBase64] = useState<string | null>(null);
  const [mimeType, setMimeType] = useState<string>("image/jpeg");
  const [isCapturingScreen, setIsCapturingScreen] = useState(false);
  const [isCameraActive, setIsCameraActive] = useState(false);
  const [analyzing, setAnalyzing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<VisionAnalysisResult | null>(null);

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const stopActiveStream = () => {
    if (streamRef.current) {
      for (const track of streamRef.current.getTracks()) {
        track.stop();
      }
      streamRef.current = null;
    }
    if (videoRef.current) {
      videoRef.current.srcObject = null;
    }
    setIsCapturingScreen(false);
    setIsCameraActive(false);
  };

  useEffect(() => {
    stopActiveStream();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [emergencyStopSignal]);

  useEffect(() => {
    return () => stopActiveStream();
  }, []);

  const captureFrameFromVideo = () => {
    const video = videoRef.current;
    if (!video || video.videoWidth === 0 || video.videoHeight === 0) {
      onNotify("No active video frame yet.");
      return;
    }
    const maxW = 1280;
    const scale = video.videoWidth > maxW ? maxW / video.videoWidth : 1;
    const canvas = document.createElement("canvas");
    canvas.width = Math.round(video.videoWidth * scale);
    canvas.height = Math.round(video.videoHeight * scale);
    const ctx = canvas.getContext("2d");
    if (!ctx) return;
    ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
    const dataUrl = canvas.toDataURL("image/jpeg", 0.82);
    setPreviewUrl(dataUrl);
    setImageBase64(dataUrl.split(",")[1] || null);
    setMimeType("image/jpeg");
    setResult(null);
    setError(null);
    onNotify("Captured frame — ready to analyze.");
  };

  const handleStartScreenShare = async () => {
    if (!screenPermissionAllowed) {
      setError("Screen capture permission is disabled in Security Center.");
      onLogAction("screen_capture", "Start share", "Blocked by permission toggle", "blocked");
      return;
    }
    if (!navigator.mediaDevices?.getDisplayMedia) {
      setError("Live screen sharing isn't supported in this browser. Upload a screenshot or use Camera instead.");
      return;
    }
    stopActiveStream();
    setError(null);
    try {
      let stream: MediaStream;
      try {
        stream = await navigator.mediaDevices.getDisplayMedia({
          video: {
            width: { ideal: 1280, max: 1920 },
            height: { ideal: 720, max: 1080 },
            frameRate: { ideal: 10, max: 15 },
          },
          audio: false,
        });
      } catch (constraintErr) {
        const name = constraintErr instanceof Error ? constraintErr.name : "";
        if (name === "NotAllowedError" || name === "AbortError") throw constraintErr;
        stream = await navigator.mediaDevices.getDisplayMedia({
          video: true,
          audio: false,
        });
      }
      streamRef.current = stream;
      stream.getVideoTracks().forEach((track) => {
        track.addEventListener("ended", () => stopActiveStream());
      });
      setIsCapturingScreen(true);
      const video = videoRef.current;
      if (video) {
        video.srcObject = stream;
        video.muted = true;
        video.playsInline = true;
        video.onloadedmetadata = () => {
          void video.play().catch(() => undefined);
        };
        void video.play().catch(() => undefined);
      }
      onLogAction("screen_capture", "getDisplayMedia", "Authorized live screen stream started", "ok");
    } catch (err) {
      const name = err instanceof Error ? err.name : "";
      if (name === "NotAllowedError" || name === "AbortError") {
        setError("Screen sharing was cancelled. Tap Share Screen to choose a tab or window.");
      } else {
        setError("Screen sharing could not start in this browser. Try uploading a screenshot or using Camera.");
      }
      stopActiveStream();
    }
  };

  const handleStartCamera = async () => {
    stopActiveStream();
    setError(null);
    if (!navigator.mediaDevices?.getUserMedia) {
      setError("Camera access is not supported in this browser.");
      return;
    }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: "environment" },
        audio: false,
      });
      streamRef.current = stream;
      if (videoRef.current) {
        videoRef.current.srcObject = stream;
        await videoRef.current.play();
      }
      setIsCameraActive(true);
    } catch {
      setError("Camera permission denied or unavailable.");
    }
  };

  const handleUploadFile = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = "";
    if (!file) return;
    if (!file.type.startsWith("image/")) {
      setError("Please select a PNG, JPG, or WebP screenshot.");
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      const img = new Image();
      img.onload = () => {
        const maxDim = 1280;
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
        if (!ctx) return;
        ctx.drawImage(img, 0, 0, width, height);
        const dataUrl = canvas.toDataURL("image/jpeg", 0.84);
        setPreviewUrl(dataUrl);
        setImageBase64(dataUrl.split(",")[1] || null);
        setMimeType("image/jpeg");
        setResult(null);
        setError(null);
      };
      img.src = typeof reader.result === "string" ? reader.result : "";
    };
    reader.readAsDataURL(file);
  };

  const handleAnalyze = async () => {
    let activeBase64 = imageBase64;
    let activeMime = mimeType;

    // Auto-capture current live screen or camera frame if user taps Analyze directly
    if ((isCapturingScreen || isCameraActive) && videoRef.current) {
      const video = videoRef.current;
      if (video.videoWidth > 0 && video.videoHeight > 0) {
        const maxW = 1280;
        const scale = video.videoWidth > maxW ? maxW / video.videoWidth : 1;
        const canvas = document.createElement("canvas");
        canvas.width = Math.round(video.videoWidth * scale);
        canvas.height = Math.round(video.videoHeight * scale);
        const ctx = canvas.getContext("2d");
        if (ctx) {
          ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
          const dataUrl = canvas.toDataURL("image/jpeg", 0.82);
          activeBase64 = dataUrl.split(",")[1] || null;
          activeMime = "image/jpeg";
          setPreviewUrl(dataUrl);
          setImageBase64(activeBase64);
          setMimeType(activeMime);
        }
      }
    }

    if (!activeBase64) {
      setError("Share your screen, open the camera, or upload a screenshot first.");
      return;
    }
    setAnalyzing(true);
    setError(null);
    try {
      const res = await apiFetch("/api/vision/analyze", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          imageBase64: activeBase64,
          mimeType: activeMime,
          mode,
          prompt: prompt.trim() || undefined,
        }),
      });
      const data = await res.json();
      if (!res.ok) {
        throw new Error(data.error || "Vision analysis failed.");
      }
      setResult(data as VisionAnalysisResult);
      onLogAction("vision_analyze", `mode=${mode}`, String(data.summary || "").slice(0, 120), "ok");
    } catch (err) {
      const msg = err instanceof Error ? err.message : "Could not analyze image.";
      setError(msg);
      onLogAction("vision_analyze", `mode=${mode}`, msg, "error");
    } finally {
      setAnalyzing(false);
    }
  };

  return (
    <div className="h-full overflow-y-auto bg-[#F6F7F9] px-4 py-6 subtle-scroll dark:bg-[#05070D] sm:px-6 lg:px-8">
      <div className="mx-auto max-w-6xl space-y-6">
        <div className="flex flex-col gap-3 sm:flex-row sm:items-end sm:justify-between">
          <div>
            <h1 className="font-display text-2xl font-semibold tracking-tight text-[#141923] dark:text-[#EDF2FA]">
              Screen Understanding &amp; Vision Lab
            </h1>
            <p className="mt-1 text-sm text-[#525C6E] dark:text-[#94A3B8]">
              Authorized screen capture, screenshot OCR, UI button detection, and Gemini Vision analysis.
            </p>
          </div>
          <div className="flex flex-wrap gap-2">
            <button
              type="button"
              onClick={isCapturingScreen ? stopActiveStream : () => void handleStartScreenShare()}
              className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-3.5 text-xs font-medium text-white hover:bg-[#0B4654] whitespace-nowrap dark:bg-[#22D3EE] dark:text-[#05070D]"
            >
              {isCapturingScreen ? <Square className="h-3.5 w-3.5" /> : <Monitor className="h-3.5 w-3.5" />}
              <span>{isCapturingScreen ? "Stop Screen" : "Share Screen"}</span>
            </button>
            <button
              type="button"
              onClick={isCameraActive ? stopActiveStream : () => void handleStartCamera()}
              className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3.5 text-xs font-medium text-[#141923] hover:border-[#0F5C6E] whitespace-nowrap dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE]"
            >
              <Camera className="h-3.5 w-3.5" />
              <span>{isCameraActive ? "Stop Camera" : "Camera"}</span>
            </button>
            <button
              type="button"
              onClick={() => fileInputRef.current?.click()}
              className="inline-flex min-h-[38px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3.5 text-xs font-medium text-[#141923] hover:border-[#0F5C6E] whitespace-nowrap dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#EDF2FA] dark:hover:border-[#22D3EE]"
            >
              <Upload className="h-3.5 w-3.5" />
              <span>Upload Screenshot</span>
            </button>
            <input
              ref={fileInputRef}
              type="file"
              accept="image/*"
              onChange={handleUploadFile}
              className="hidden"
            />
          </div>
        </div>

        {/* Honest Security / Android Native Scope Note */}
        <div className="flex items-start gap-3 rounded-xl border border-[#DDE2E8] bg-white px-4 py-3 text-xs text-[#525C6E] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#94A3B8]">
          <ShieldAlert className="mt-0.5 h-4 w-4 shrink-0 text-[#7C3AED] dark:text-[#C084FC]" />
          <p>
            Web apps use authorized browser screen sharing (<span className="font-mono">getDisplayMedia</span>), camera, and uploads with Gemini Vision OCR. Direct OS taps, swipes, long-press, back/home, and app switching are built directly into the Android APK using its internal Accessibility Service (enable it in Settings &rarr; Permissions) — Ankita never bypasses device security.
          </p>
        </div>

        <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
          {/* Capture & Controls */}
          <section className="space-y-4 rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
            <div className="relative flex aspect-video items-center justify-center overflow-hidden rounded-xl border border-dashed border-[#DDE2E8] bg-[#F6F7F9] dark:border-[#1E2940] dark:bg-[#05070D]">
              <video
                ref={videoRef}
                autoPlay
                muted
                playsInline
                className={`h-full w-full object-contain ${
                  isCapturingScreen || isCameraActive ? "block" : "hidden"
                }`}
              />
              {!isCapturingScreen && !isCameraActive && previewUrl && (
                <img
                  src={previewUrl}
                  alt="Captured screen preview"
                  className="h-full w-full object-contain"
                />
              )}
              {!isCapturingScreen && !isCameraActive && !previewUrl && (
                <div className="px-6 text-center">
                  <Eye className="mx-auto h-8 w-8 text-[#94A3B8]" />
                  <p className="mt-2 text-sm font-medium text-[#141923] dark:text-[#EDF2FA]">
                    No screen captured yet
                  </p>
                  <p className="mt-1 text-xs text-[#525C6E] dark:text-[#94A3B8]">
                    Share a window/tab, open your camera, or upload a screenshot.
                  </p>
                </div>
              )}
            </div>

            {(isCapturingScreen || isCameraActive) && (
              <button
                type="button"
                onClick={captureFrameFromVideo}
                className="inline-flex min-h-[42px] w-full items-center justify-center gap-2 rounded-xl bg-gradient-to-r from-[#0891B2] to-[#7C3AED] px-4 text-sm font-medium text-white"
              >
                <ScanText className="h-4 w-4" />
                <span>Freeze Frame for Analysis</span>
              </button>
            )}

            <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
              {(
                [
                  { id: "general", label: "Full Scan" },
                  { id: "ocr", label: "OCR Text" },
                  { id: "ui_elements", label: "UI Elements" },
                  { id: "solve", label: "Solve Screen" },
                ] as const
              ).map((m) => (
                <button
                  key={m.id}
                  type="button"
                  onClick={() => setMode(m.id)}
                  className={`min-h-[36px] rounded-lg border text-xs font-medium transition-colors ${
                    mode === m.id
                      ? "border-[#0F5C6E] bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#22D3EE] dark:bg-[#121A2B] dark:text-[#22D3EE]"
                      : "border-[#DDE2E8] text-[#525C6E] hover:text-[#141923] dark:border-[#1E2940] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
                  }`}
                >
                  {m.label}
                </button>
              ))}
            </div>

            <div className="space-y-2">
              <input
                type="text"
                value={prompt}
                onChange={(e) => setPrompt(e.target.value)}
                placeholder="Optional question (e.g., which button downloads the invoice?)"
                className="min-h-[42px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] placeholder:text-[#6B7689] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA] dark:focus:border-[#22D3EE]"
              />
              <button
                type="button"
                onClick={() => void handleAnalyze()}
                disabled={analyzing || !imageBase64}
                className="inline-flex min-h-[44px] w-full items-center justify-center gap-2 rounded-xl bg-[#0F5C6E] px-4 text-sm font-medium text-white hover:bg-[#0B4654] disabled:opacity-45 dark:bg-[#22D3EE] dark:text-[#05070D]"
              >
                {analyzing ? <Loader2 className="h-4 w-4 animate-spin" /> : <Eye className="h-4 w-4" />}
                <span>{analyzing ? "Analyzing with Gemini Vision..." : "Analyze Screen"}</span>
              </button>
            </div>

            {error && (
              <p className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2.5 text-xs text-rose-700 dark:text-rose-300">
                {error}
              </p>
            )}
          </section>

          {/* Analysis Results */}
          <section className="space-y-4 rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
            <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#EDF2FA]">
              Vision Analysis Output
            </h2>

            {!result ? (
              <p className="py-12 text-center text-sm text-[#525C6E] dark:text-[#94A3B8]">
                Capture or upload an image and run Analyze Screen to view OCR text, UI controls, and guided next steps.
              </p>
            ) : (
              <div className="space-y-4">
                {result.containsSensitiveData && (
                  <div className="flex items-start gap-2.5 rounded-xl border border-amber-500/40 bg-amber-500/10 p-3 text-xs text-amber-800 dark:text-amber-300">
                    <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
                    <div>
                      <p className="font-semibold">Sensitive screen content detected</p>
                      <p className="mt-0.5">{result.sensitiveNote || "Protect passwords, OTPs, or financial details before sharing."}</p>
                    </div>
                  </div>
                )}

                <div>
                  <p className="text-xs font-semibold text-[#525C6E] dark:text-[#94A3B8]">
                    Summary
                  </p>
                  <p className="mt-1 text-sm leading-relaxed text-[#141923] dark:text-[#EDF2FA]">
                    {result.summary}
                  </p>
                </div>

                {result.ocrText && (
                  <div>
                    <div className="flex items-center justify-between">
                      <p className="text-xs font-semibold text-[#525C6E] dark:text-[#94A3B8]">
                        Extracted OCR Text
                      </p>
                      <button
                        type="button"
                        onClick={() => {
                          void navigator.clipboard?.writeText(result.ocrText);
                          onNotify("Copied OCR text");
                        }}
                        className="inline-flex items-center gap-1 text-xs font-medium text-[#0F5C6E] hover:underline dark:text-[#22D3EE]"
                      >
                        <Copy className="h-3 w-3" />
                        <span>Copy</span>
                      </button>
                    </div>
                    <pre className="mt-1.5 max-h-40 overflow-auto rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 font-mono text-xs whitespace-pre-wrap text-[#141923] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#CBD5E1]">
                      {result.ocrText}
                    </pre>
                  </div>
                )}

                {result.detectedElements.length > 0 && (
                  <div>
                    <p className="text-xs font-semibold text-[#525C6E] dark:text-[#94A3B8]">
                      Detected UI Elements ({result.detectedElements.length})
                    </p>
                    <div className="mt-2 max-h-48 space-y-2 overflow-y-auto subtle-scroll">
                      {result.detectedElements.map((el, i) => (
                        <div
                          key={`${el.label}-${i}`}
                          className="flex items-start justify-between gap-2 rounded-lg border border-[#EDF0F4] px-3 py-2 text-xs dark:border-[#1E2940]"
                        >
                          <div>
                            <p className="font-medium text-[#141923] dark:text-[#EDF2FA]">
                              {el.label}
                            </p>
                            <p className="text-[#525C6E] dark:text-[#94A3B8]">{el.purpose}</p>
                          </div>
                          <span className="shrink-0 font-mono text-[11px] text-[#525C6E] dark:text-[#C084FC]">
                            {el.kind} · {el.region}
                          </span>
                        </div>
                      ))}
                    </div>
                  </div>
                )}

                {result.suggestedActions.length > 0 && (
                  <div>
                    <p className="text-xs font-semibold text-[#525C6E] dark:text-[#94A3B8]">
                      Guided Next Actions
                    </p>
                    <ul className="mt-1.5 space-y-1.5">
                      {result.suggestedActions.map((act, i) => (
                        <li
                          key={i}
                          className="flex items-center justify-between gap-2 text-xs text-[#141923] dark:text-[#CBD5E1]"
                        >
                          <span>{act}</span>
                          <button
                            type="button"
                            onClick={() => onAskChat(act)}
                            className="shrink-0 text-[#0F5C6E] hover:underline dark:text-[#22D3EE]"
                          >
                            Ask Chat
                          </button>
                        </li>
                      ))}
                    </ul>
                  </div>
                )}
              </div>
            )}
          </section>
        </div>
      </div>
    </div>
  );
}
