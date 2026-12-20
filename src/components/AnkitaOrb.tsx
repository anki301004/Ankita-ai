import React, { useEffect, useRef, useState } from "react";

export type AnkitaOrbState =
  | "idle"
  | "connecting"
  | "listening"
  | "thinking"
  | "speaking";

interface AnkitaOrbProps {
  state: AnkitaOrbState;
  /** Live audio/voice energy level 0..1 for real-time reactivity */
  level?: number;
  size?: "xs" | "sm" | "md" | "lg" | "xl";
  /** Show the crisp frosted-glass Ankita emblem inside the glass core */
  showEmblem?: boolean;
  /** Optional live microphone AnalyserNode used while listening */
  inputAnalyserRef?: React.MutableRefObject<AnalyserNode | null>;
  /** Optional live playback AnalyserNode used while speaking */
  outputAnalyserRef?: React.MutableRefObject<AnalyserNode | null>;
  /** Render a sleek mirrored 21-bar live frequency strip beneath the orb */
  showSpectrumBar?: boolean;
  className?: string;
}

const SIZE_MAP = {
  xs: {
    box: "h-7 w-7",
    core: "h-6 w-6",
    ringInset: "-inset-0.5",
    tickCount: 0,
    tickH: 0,
    tickW: 0,
    tickRadius: 0,
    waveBaseR: 0,
    waveAmp: 0,
  },
  sm: {
    box: "h-11 w-11",
    core: "h-8 w-8",
    ringInset: "-inset-0.5",
    tickCount: 0,
    tickH: 0,
    tickW: 0,
    tickRadius: 0,
    waveBaseR: 0,
    waveAmp: 0,
  },
  md: {
    box: "h-16 w-16",
    core: "h-10.5 w-10.5",
    ringInset: "inset-1",
    tickCount: 16,
    tickH: 6,
    tickW: 2,
    tickRadius: 29,
    waveBaseR: 72,
    waveAmp: 12,
  },
  lg: {
    box: "h-36 w-36",
    core: "h-22 w-22",
    ringInset: "inset-2",
    tickCount: 24,
    tickH: 10,
    tickW: 2.25,
    tickRadius: 63,
    waveBaseR: 70,
    waveAmp: 14,
  },
  xl: {
    box: "h-52 w-52 sm:h-56 sm:w-56",
    core: "h-30 w-30 sm:h-34 sm:w-34",
    ringInset: "inset-3",
    tickCount: 32,
    tickH: 14,
    tickW: 2.5,
    tickRadius: 92,
    waveBaseR: 71,
    waveAmp: 16,
  },
} as const;

const NUM_BANDS = 16;
const WAVE_POINTS = 48;
const SPECTRUM_BAR_COUNT = 21; // mirrored center-out odd count

/** Shortest signed angle delta (-180..180] so idle homing never spins the long way around */
function shortestAngleToZero(angleDeg: number): number {
  const norm = (((angleDeg % 360) + 540) % 360) - 180;
  return -norm;
}

/** Builds a smooth closed circular SVG path displaced by live radial frequency energy */
function buildCircularWavePath(
  bands: Float32Array,
  baseR: number,
  maxAmp: number,
  phase: number,
  harmonicBoost: number,
  direction: 1 | -1
): string {
  const cx = 110;
  const cy = 110;
  const pts: Array<{ x: number; y: number }> = [];

  for (let i = 0; i < WAVE_POINTS; i++) {
    const theta = (i / WAVE_POINTS) * Math.PI * 2;
    // Mirror FFT energy symmetrically around the circle
    const normPos = i / WAVE_POINTS;
    const mirrorPos = normPos <= 0.5 ? normPos * 2 : (1 - normPos) * 2;
    const bandIdx = Math.min(NUM_BANDS - 1, Math.floor(mirrorPos * NUM_BANDS));
    const energy = bands[bandIdx] ?? 0;

    // Gentle traveling liquid wave modulated by real voice frequency energy
    const ripple =
      Math.sin(theta * 5 + phase * direction) * 0.55 +
      Math.sin(theta * 3 - phase * 0.7 * direction) * 0.45;
    const r = baseR + (energy * maxAmp + ripple * maxAmp * harmonicBoost * (0.28 + energy * 0.92));
    pts.push({
      x: cx + Math.cos(theta) * r,
      y: cy + Math.sin(theta) * r,
    });
  }

  // Smooth closed quadratic Bezier loop through midpoints
  let d = "";
  for (let i = 0; i < WAVE_POINTS; i++) {
    const curr = pts[i];
    const next = pts[(i + 1) % WAVE_POINTS];
    const midX = (curr.x + next.x) * 0.5;
    const midY = (curr.y + next.y) * 0.5;
    if (i === 0) {
      const prev = pts[WAVE_POINTS - 1];
      d += `M ${((prev.x + curr.x) * 0.5).toFixed(1)} ${((prev.y + curr.y) * 0.5).toFixed(1)} `;
    }
    d += `Q ${curr.x.toFixed(1)} ${curr.y.toFixed(1)} ${midX.toFixed(1)} ${midY.toFixed(1)} `;
  }
  return d + "Z";
}

export function AnkitaOrb({
  state,
  level = 0,
  size = "lg",
  showEmblem = true,
  inputAnalyserRef,
  outputAnalyserRef,
  showSpectrumBar = false,
  className = "",
}: AnkitaOrbProps) {
  const dims = SIZE_MAP[size];
  const clamped = Math.max(0, Math.min(1, level));

  // Refs for zero-re-render 60/120fps physics & real-time FFT spectrum animation
  const stateRef = useRef<AnkitaOrbState>(state);
  const targetLevelRef = useRef<number>(clamped);
  const smoothLevelRef = useRef<number>(0);

  const emblemAngleRef = useRef<number>(0);
  const emblemVelRef = useRef<number>(0);
  const outerRingAngleRef = useRef<number>(0);
  const innerRingAngleRef = useRef<number>(0);
  const tickPhaseRef = useRef<number>(0);

  const fftDataRef = useRef<Uint8Array<ArrayBuffer> | null>(null);
  const smoothBandsRef = useRef<Float32Array>(new Float32Array(NUM_BANDS));

  const emblemRef = useRef<HTMLImageElement | null>(null);
  const outerRingRef = useRef<HTMLDivElement | null>(null);
  const innerRingRef = useRef<HTMLDivElement | null>(null);
  const coreRef = useRef<HTMLDivElement | null>(null);
  const haloRef = useRef<HTMLDivElement | null>(null);
  const waveOuterRef = useRef<SVGPathElement | null>(null);
  const waveInnerRef = useRef<SVGPathElement | null>(null);
  const tickGroupRef = useRef<HTMLDivElement | null>(null);
  const tickRefs = useRef<(HTMLSpanElement | null)[]>([]);
  const barRefs = useRef<(HTMLSpanElement | null)[]>([]);

  const [showSettle, setShowSettle] = useState(false);
  const prevStateRef = useRef<AnkitaOrbState>(state);

  stateRef.current = state;
  targetLevelRef.current = clamped;

  // One-shot settle ring when finishing a reply or thought
  useEffect(() => {
    const prev = prevStateRef.current;
    prevStateRef.current = state;
    if (
      (prev === "speaking" || prev === "thinking") &&
      (state === "idle" || state === "listening")
    ) {
      setShowSettle(true);
      const t = window.setTimeout(() => setShowSettle(false), 720);
      return () => window.clearTimeout(t);
    }
  }, [state]);

  // Real-time inertia physics + live FFT frequency engine
  useEffect(() => {
    if (size === "xs") return;
    if (typeof window === "undefined") return;
    const prefersReduced =
      window.matchMedia &&
      window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    if (prefersReduced) return;

    let rafId = 0;
    let lastTime = performance.now();
    const originTime = lastTime;

    const step = (now: number) => {
      const dt = Math.min(0.05, Math.max(0.001, (now - lastTime) / 1000));
      lastTime = now;
      const elapsed = (now - originTime) / 1000;

      const s = stateRef.current;
      const targetLvl = targetLevelRef.current;
      const bands = smoothBandsRef.current;

      // Read live FFT spectrum from microphone (listening) or Ankita's speech (speaking)
      const activeAnalyser =
        s === "speaking"
          ? outputAnalyserRef?.current ?? null
          : s === "listening"
          ? inputAnalyserRef?.current ?? null
          : null;

      let hasLiveFft = false;
      let fftEnergySum = 0;

      if (activeAnalyser && activeAnalyser.frequencyBinCount > 0) {
        const binCount = activeAnalyser.frequencyBinCount;
        if (!fftDataRef.current || fftDataRef.current.length !== binCount) {
          fftDataRef.current = new Uint8Array(new ArrayBuffer(binCount));
        }
        activeAnalyser.getByteFrequencyData(fftDataRef.current);
        const raw = fftDataRef.current;
        hasLiveFft = true;

        for (let b = 0; b < NUM_BANDS; b++) {
          // Focus on human speech range (lower 78% of Nyquist bins) for lively natural movement
          const srcPos = (b / NUM_BANDS) * Math.max(1, binCount * 0.78);
          const idx0 = Math.min(binCount - 1, Math.floor(srcPos));
          const idx1 = Math.min(binCount - 1, idx0 + 1);
          const frac = srcPos - idx0;
          const rawVal = ((raw[idx0] * (1 - frac) + raw[idx1] * frac) / 255);
          // Perceptual boost so normal conversational volume animates richly
          const shaped = Math.min(1, Math.pow(rawVal, 0.78) * (s === "speaking" ? 1.38 : 1.55));
          const attack = shaped > bands[b] ? 22 : 9.5;
          bands[b] += (shaped - bands[b]) * Math.min(1, dt * attack);
          fftEnergySum += bands[b];
        }
      }

      // Smooth fallback / synthetic vocal formant wave (for Wake Overlay TTS or quiet idle breath)
      const liveLevelFallback = hasLiveFft ? Math.min(1, (fftEnergySum / NUM_BANDS) * 1.45) : targetLvl;
      const effectiveTarget = Math.max(targetLvl * (hasLiveFft ? 0.35 : 1), liveLevelFallback);
      const lvlRate = effectiveTarget > smoothLevelRef.current ? 15 : 7;
      smoothLevelRef.current +=
        (effectiveTarget - smoothLevelRef.current) * Math.min(1, dt * lvlRate);
      if (smoothLevelRef.current < 0.004 && effectiveTarget === 0) {
        smoothLevelRef.current = 0;
      }
      const lvl = smoothLevelRef.current;

      if (!hasLiveFft) {
        for (let b = 0; b < NUM_BANDS; b++) {
          const frac = b / NUM_BANDS;
          let synth = 0;
          if (s === "speaking") {
            const f1 = Math.abs(Math.sin(elapsed * 7.8 + b * 0.72));
            const f2 = Math.abs(Math.sin(elapsed * 4.1 - b * 1.05 + 1.2));
            const envelope = 1 - Math.abs(frac - 0.32) * 0.72;
            synth = Math.min(1, (0.14 + lvl * 0.95) * (f1 * 0.6 + f2 * 0.4) * Math.max(0.35, envelope));
          } else if (s === "listening") {
            const calm = Math.abs(Math.sin(elapsed * 3.1 + b * 0.58));
            synth = Math.min(1, (0.08 + lvl * 0.82) * (0.45 + calm * 0.55));
          } else if (s === "thinking" || s === "connecting") {
            const sweep = Math.exp(-Math.pow((frac - ((elapsed * 0.75) % 1)) * 4.5, 2));
            synth = 0.08 + sweep * 0.45;
          } else {
            const idleWave = 0.5 + 0.5 * Math.sin(elapsed * 1.5 + b * 0.45);
            synth = 0.04 + idleWave * 0.05;
          }
          const rate = synth > bands[b] ? 16 : 7;
          bands[b] += (synth - bands[b]) * Math.min(1, dt * rate);
        }
      }

      // Extract macro voice frequency bands to drive the frosted-glass "A" star emblem
      const bass = (bands[0] + bands[1] + bands[2]) / 3;
      const mid = (bands[3] + bands[4] + bands[5] + bands[6] + bands[7]) / 5;
      const treble = (bands[9] + bands[10] + bands[11] + bands[12] + bands[13]) / 5;

      // Target rotational velocities (deg/s) with real momentum per response state
      let targetEmblemVel = 0;
      let targetOuterVel = 18;
      let targetInnerVel = -24;
      let emblemScale = 1;
      let coreScale = 1;
      let haloScale = 1;
      let haloOpacity = 0.42;
      let brightness = 1;
      let saturate = 1;

      if (s === "idle") {
        // Magnetic compass homing smoothly back to crisp upright 0°
        const err = shortestAngleToZero(emblemAngleRef.current);
        const springVel = Math.max(-72, Math.min(72, err * 2.8));
        targetEmblemVel = Math.abs(err) < 0.15 ? 0 : springVel;
        if (Math.abs(err) < 0.15 && Math.abs(emblemVelRef.current) < 1) {
          emblemAngleRef.current = 0;
        }
        targetOuterVel = 20;
        targetInnerVel = -14;
        const idleBreath = 0.5 + 0.5 * Math.sin(elapsed * 1.45);
        emblemScale = 1 + idleBreath * 0.015;
        coreScale = 1 + idleBreath * 0.018;
        haloScale = 0.98 + idleBreath * 0.08;
        haloOpacity = 0.34 + idleBreath * 0.16;
        brightness = 1 + idleBreath * 0.03;
      } else if (s === "connecting") {
        // Focused magnetic lock-on sweep
        const desiredAngle = Math.sin(elapsed * 3.8) * 18;
        const err = desiredAngle - (((emblemAngleRef.current + 540) % 360) - 180);
        targetEmblemVel = err * 6.5;
        targetOuterVel = 135;
        targetInnerVel = -112;
        emblemScale = 0.98 + 0.04 * (0.5 + 0.5 * Math.sin(elapsed * 4.2));
        coreScale = 1 + 0.03 * Math.sin(elapsed * 4.2);
        haloScale = 1.06 + 0.08 * Math.sin(elapsed * 3.2);
        haloOpacity = 0.62;
        brightness = 1.06;
        saturate = 1.08;
      } else if (s === "listening") {
        // Attentive calm spin driven by YOUR voice frequency bands
        targetEmblemVel = 12 + mid * 68 + bass * 18;
        targetOuterVel = 40 + mid * 85 + treble * 32;
        targetInnerVel = -(30 + mid * 60);
        emblemScale = 1 + bass * 0.055;
        coreScale = 1 + bass * 0.095 + mid * 0.02;
        haloScale = 1.04 + bass * 0.24 + mid * 0.1;
        haloOpacity = 0.5 + Math.max(lvl, bass) * 0.4;
        brightness = 1.03 + treble * 0.12;
        saturate = 1.05 + mid * 0.1;
      } else if (s === "thinking") {
        // Precision chronometer cadence: surge, evaluate, surge forward
        const wave = Math.sin(elapsed * 2.6);
        const pulse = 0.5 + 0.5 * Math.cos(elapsed * 2.6 - 0.6);
        targetEmblemVel = 38 + pulse * 108;
        targetOuterVel = 128 + wave * 64;
        targetInnerVel = -(96 + (1 - pulse) * 78);
        emblemScale = 0.985 + pulse * 0.045;
        coreScale = 1.0 + pulse * 0.04;
        haloScale = 1.06 + pulse * 0.1;
        haloOpacity = 0.58 + pulse * 0.2;
        brightness = 1.05 + pulse * 0.07;
        saturate = 1.08 + pulse * 0.08;
      } else if (s === "speaking") {
        // Real vocal frequency choreography: bass swells orb, mids surge rotation, treble shimmers glass
        const cadence = 0.5 + 0.5 * Math.sin(elapsed * 3.8);
        targetEmblemVel = 32 + mid * 135 + bass * 38 + cadence * 12;
        targetOuterVel = 82 + mid * 138 + treble * 58;
        targetInnerVel = -(64 + bass * 98 + treble * 45);
        emblemScale = 1.01 + bass * 0.085;
        coreScale = 1.015 + bass * 0.125 + mid * 0.035;
        haloScale = 1.08 + bass * 0.28 + mid * 0.12;
        haloOpacity = 0.62 + Math.max(lvl, bass, mid) * 0.34;
        brightness = 1.06 + treble * 0.18 + mid * 0.05;
        saturate = 1.1 + mid * 0.14 + treble * 0.08;
      }

      // Exponential velocity inertia smoothing (real mass, zero snapping)
      const inertia = s === "speaking" || s === "connecting" ? 6.5 : 4.4;
      emblemVelRef.current +=
        (targetEmblemVel - emblemVelRef.current) * Math.min(1, dt * inertia);

      emblemAngleRef.current += emblemVelRef.current * dt;
      outerRingAngleRef.current += targetOuterVel * dt;
      innerRingAngleRef.current += targetInnerVel * dt;

      if (s === "speaking" || s === "listening") {
        tickPhaseRef.current += dt * (s === "speaking" ? 16 + mid * 34 : 7 + mid * 18);
      }

      // Apply GPU-composited transforms directly to DOM nodes
      if (emblemRef.current) {
        emblemRef.current.style.transform = `rotate(${emblemAngleRef.current.toFixed(2)}deg) scale(${emblemScale.toFixed(4)})`;
        emblemRef.current.style.filter = `brightness(${brightness.toFixed(3)}) saturate(${saturate.toFixed(3)})`;
      }

      if (coreRef.current) {
        coreRef.current.style.transform = `scale(${coreScale.toFixed(4)})`;
      }

      if (outerRingRef.current) {
        outerRingRef.current.style.transform = `rotate(${outerRingAngleRef.current.toFixed(2)}deg)`;
      }

      if (innerRingRef.current) {
        innerRingRef.current.style.transform = `rotate(${innerRingAngleRef.current.toFixed(2)}deg)`;
      }

      if (haloRef.current) {
        haloRef.current.style.transform = `scale(${haloScale.toFixed(4)})`;
        haloRef.current.style.opacity = Math.min(0.96, haloOpacity).toFixed(3);
      }

      // Morphing circular liquid frequency contour waves around the core
      if (dims.waveBaseR > 0 && (s === "speaking" || s === "listening")) {
        const ampScale = s === "speaking" ? 1.15 : 0.78;
        const boost = s === "speaking" ? 0.36 : 0.24;
        if (waveOuterRef.current) {
          waveOuterRef.current.setAttribute(
            "d",
            buildCircularWavePath(
              bands,
              dims.waveBaseR + 2,
              dims.waveAmp * ampScale,
              elapsed * (s === "speaking" ? 4.4 : 2.3),
              boost,
              1
            )
          );
          waveOuterRef.current.style.opacity = (
            s === "speaking" ? 0.42 + mid * 0.48 : 0.26 + Math.max(lvl, mid) * 0.42
          ).toFixed(3);
        }
        if (waveInnerRef.current) {
          waveInnerRef.current.setAttribute(
            "d",
            buildCircularWavePath(
              bands,
              dims.waveBaseR - 2,
              dims.waveAmp * ampScale * 0.72,
              elapsed * (s === "speaking" ? 5.6 : 2.9),
              boost * 0.85,
              -1
            )
          );
          waveInnerRef.current.style.opacity = (
            s === "speaking" ? 0.52 + treble * 0.45 : 0.3 + bass * 0.42
          ).toFixed(3);
        }
      }

      // Radial acoustic frequency crown bars (symmetrical low -> high -> low around perimeter)
      if (dims.tickCount > 0 && tickGroupRef.current && (s === "speaking" || s === "listening")) {
        tickGroupRef.current.style.transform = `rotate(${tickPhaseRef.current.toFixed(2)}deg)`;
        const half = dims.tickCount / 2;
        for (let i = 0; i < dims.tickCount; i++) {
          const el = tickRefs.current[i];
          if (!el) continue;
          const angle = (360 / dims.tickCount) * i;
          const symIdx = i < half ? i : dims.tickCount - 1 - i;
          const bandIdx = Math.min(NUM_BANDS - 1, Math.floor((symIdx / half) * NUM_BANDS));
          const energy = bands[bandIdx] ?? 0;
          const minScale = s === "speaking" ? 0.28 : 0.22;
          const scaleY = Math.min(1.65, minScale + energy * (s === "speaking" ? 1.4 : 1.05));
          el.style.transform = `rotate(${angle}deg) translateY(-${dims.tickRadius}px) scaleY(${scaleY.toFixed(3)})`;
          el.style.opacity = Math.min(
            1,
            (s === "speaking" ? 0.48 : 0.34) + energy * 0.56
          ).toFixed(3);
        }
      }

      // Mirrored 21-bar linear frequency visualizer strip under the orb
      if (showSpectrumBar) {
        const center = Math.floor(SPECTRUM_BAR_COUNT / 2);
        for (let i = 0; i < SPECTRUM_BAR_COUNT; i++) {
          const bar = barRefs.current[i];
          if (!bar) continue;
          const dist = Math.abs(i - center) / center; // 0 center (bass), 1 edge (treble)
          const bandIdx = Math.min(NUM_BANDS - 1, Math.floor(dist * (NUM_BANDS - 1)));
          let h = 0.14;
          if (s === "speaking" || s === "listening") {
            const energy = bands[bandIdx] ?? 0;
            const centerWeight = 1 - dist * 0.28;
            h = Math.min(1, 0.14 + energy * (s === "speaking" ? 0.92 : 0.72) * centerWeight);
          } else if (s === "thinking" || s === "connecting") {
            const wave = Math.sin(elapsed * 5.2 - dist * 4.5);
            h = 0.18 + Math.max(0, wave) * 0.45;
          } else {
            const gentle = 0.5 + 0.5 * Math.sin(elapsed * 2.1 - dist * 3.0);
            h = 0.12 + gentle * 0.12;
          }
          bar.style.transform = `scaleY(${h.toFixed(3)})`;
          bar.style.opacity = (
            s === "idle"
              ? 0.35 + h * 0.4
              : 0.45 + h * 0.55
          ).toFixed(3);
        }
      }

      rafId = window.requestAnimationFrame(step);
    };

    rafId = window.requestAnimationFrame(step);
    return () => window.cancelAnimationFrame(rafId);
  }, [size, dims.tickCount, dims.tickRadius, dims.waveBaseR, dims.waveAmp, inputAnalyserRef, outputAnalyserRef, showSpectrumBar]);

  const isListening = state === "listening";
  const isSpeaking = state === "speaking";
  const isThinking = state === "thinking";
  const isConnecting = state === "connecting";
  const isReactive = isListening || isSpeaking;
  const isActive = isListening || isSpeaking || isThinking || isConnecting;

  const sheenClass =
    isSpeaking || isThinking || isConnecting
      ? "ankita-sheen-fast"
      : "ankita-sheen-sweep";

  const wrapperFloatClass = state === "idle" && size !== "xs" ? "ankita-orb-float" : "";

  const orbNode = (
    <div
      className={`relative inline-flex shrink-0 items-center justify-center select-none ${dims.box} ${wrapperFloatClass} ${
        showSpectrumBar ? "" : className
      }`}
      aria-hidden="true"
    >
      {/* Ambient cyan-to-purple optical halo glow */}
      <div
        ref={haloRef}
        className="pointer-events-none absolute inset-0 rounded-full blur-xl opacity-45"
        style={{
          background: isListening
            ? "radial-gradient(circle, rgba(34,211,238,0.68) 0%, rgba(168,85,247,0.34) 52%, rgba(5,7,13,0) 76%)"
            : isSpeaking
            ? "radial-gradient(circle, rgba(103,232,249,0.72) 0%, rgba(168,85,247,0.42) 50%, rgba(5,7,13,0) 76%)"
            : "radial-gradient(circle, rgba(34,211,238,0.52) 0%, rgba(168,85,247,0.28) 54%, rgba(5,7,13,0) 76%)",
        }}
      />

      {/* Morphing dual circular audio frequency waves (speaking & listening) */}
      {dims.waveBaseR > 0 && isReactive && (
        <svg
          viewBox="0 0 220 220"
          className="pointer-events-none absolute inset-0 h-full w-full overflow-visible"
          aria-hidden="true"
        >
          <path
            ref={waveOuterRef}
            fill="none"
            stroke={isSpeaking ? "#A855F7" : "#22D3EE"}
            strokeWidth={size === "xl" ? 2.2 : 2.6}
            strokeLinejoin="round"
            style={{ opacity: 0.45 }}
          />
          <path
            ref={waveInnerRef}
            fill="none"
            stroke={isSpeaking ? "#67E8F9" : "#C084FC"}
            strokeWidth={size === "xl" ? 1.5 : 1.9}
            strokeLinejoin="round"
            style={{ opacity: 0.55 }}
          />
        </svg>
      )}

      {/* Precision rotating circular acoustic frequency crown */}
      {dims.tickCount > 0 && isReactive && (
        <div
          ref={tickGroupRef}
          className="pointer-events-none absolute inset-0 flex items-center justify-center"
        >
          {Array.from({ length: dims.tickCount }).map((_, idx) => {
            const angle = (360 / dims.tickCount) * idx;
            return (
              <span
                key={idx}
                ref={(el) => {
                  tickRefs.current[idx] = el;
                }}
                className={`absolute rounded-full ${
                  isSpeaking
                    ? "bg-gradient-to-t from-[#A855F7] via-[#22D3EE] to-[#E6F8FC]"
                    : "bg-gradient-to-t from-[#0891B2] via-[#22D3EE] to-[#C084FC]"
                }`}
                style={{
                  width: `${dims.tickW}px`,
                  height: `${dims.tickH}px`,
                  transform: `rotate(${angle}deg) translateY(-${dims.tickRadius}px) scaleY(0.28)`,
                  opacity: isSpeaking ? 0.65 : 0.45,
                }}
              />
            );
          })}
        </div>
      )}

      {/* Velocity-coupled luminous conic glass rim ring */}
      <div
        ref={outerRingRef}
        className={`pointer-events-none absolute rounded-full ${dims.ringInset} ${
          size === "xs" && isActive ? "ankita-orb-spin-slow" : ""
        }`}
        style={{
          background: isSpeaking
            ? "conic-gradient(from 0deg, #E6F8FC 0deg, #22D3EE 75deg, #A855F7 175deg, #67E8F9 265deg, #E6F8FC 360deg)"
            : isThinking || isConnecting
            ? "conic-gradient(from 0deg, #C084FC 0deg, #22D3EE 95deg, rgba(168,85,247,0.18) 200deg, #22D3EE 300deg, #C084FC 360deg)"
            : isListening
            ? "conic-gradient(from 0deg, #67E8F9 0deg, #06B6D4 85deg, #A855F7 210deg, #22D3EE 310deg, #67E8F9 360deg)"
            : "conic-gradient(from 0deg, rgba(103,232,249,0.72) 0deg, rgba(34,211,238,0.45) 95deg, rgba(168,85,247,0.38) 215deg, rgba(34,211,238,0.35) 305deg, rgba(103,232,249,0.72) 360deg)",
          opacity: isActive ? 0.96 : 0.78,
          WebkitMask:
            "radial-gradient(farthest-side, transparent calc(100% - 3px), #000 calc(100% - 2.5px))",
          mask: "radial-gradient(farthest-side, transparent calc(100% - 3px), #000 calc(100% - 2.5px))",
        }}
      />

      {/* Counter-rotating brushed platinum hairline arc for optical parallax depth */}
      {isActive && size !== "xs" && (
        <div
          ref={innerRingRef}
          className="pointer-events-none absolute inset-0 rounded-full"
          style={{
            background:
              "conic-gradient(from 180deg, rgba(230,248,252,0.85) 0deg, rgba(56,163,184,0.38) 55deg, transparent 130deg, transparent 250deg, rgba(156,226,238,0.5) 320deg, rgba(230,248,252,0.85) 360deg)",
            WebkitMask:
              "radial-gradient(farthest-side, transparent calc(100% - 1.5px), #000 calc(100% - 1px))",
            mask: "radial-gradient(farthest-side, transparent calc(100% - 1.5px), #000 calc(100% - 1px))",
            opacity: isSpeaking ? 0.9 : 0.62,
          }}
        />
      )}

      {/* Concentric sonar ripples during listening / speaking */}
      {isReactive && (
        <>
          <span className="pointer-events-none absolute inset-2 rounded-full border border-[#38A3B8]/45 ankita-orb-ripple" />
          <span className="pointer-events-none absolute inset-2 rounded-full border border-[#BCECF5]/30 ankita-orb-ripple-delayed" />
        </>
      )}

      {/* One-shot settle shockwave when a reply finishes */}
      {showSettle && (
        <span className="pointer-events-none absolute inset-1 rounded-full border border-[#9CE2EE]/75 ankita-settle" />
      )}

      {/* Core glass lens holding the crisp teal frosted-glass "A" star emblem */}
      <div
        ref={coreRef}
        className={`relative flex items-center justify-center overflow-hidden rounded-full ring-1 ring-inset ring-white/25 shadow-[0_14px_38px_-10px_rgba(7,25,33,0.78)] ${dims.core}`}
        style={{
          background:
            "radial-gradient(circle at 30% 25%, #135B6B 0%, #0A3743 48%, #051319 100%)",
        }}
      >
        {showEmblem && (
          <img
            ref={emblemRef}
            src="/pwa-512x512.png"
            alt=""
            className="h-full w-full rounded-full object-cover will-change-transform"
          />
        )}

        {/* Sweeping specular glass sheen across the lens */}
        {size !== "xs" && (
          <div
            className={`pointer-events-none absolute inset-y-0 -left-1/2 w-1/2 bg-gradient-to-r from-transparent via-white/25 to-transparent ${sheenClass}`}
          />
        )}

        {/* Subtle optical glass dome rim highlight */}
        <div
          className="pointer-events-none absolute inset-0 rounded-full"
          style={{
            background:
              "radial-gradient(circle at 28% 22%, rgba(230,248,252,0.18) 0%, rgba(230,248,252,0) 46%)",
          }}
        />
      </div>
    </div>
  );

  if (!showSpectrumBar) {
    return orbNode;
  }

  return (
    <div className={`inline-flex flex-col items-center gap-3 ${className}`}>
      {orbNode}

      {/* Sleek mirrored 21-bar live audio frequency equalizer strip */}
      <div
        className="flex h-8 items-center justify-center gap-1"
        aria-hidden="true"
      >
        {Array.from({ length: SPECTRUM_BAR_COUNT }).map((_, i) => (
          <span
            key={i}
            ref={(el) => {
              barRefs.current[i] = el;
            }}
            className={`h-full w-[3px] origin-center rounded-full will-change-transform ${
              isSpeaking
                ? "bg-gradient-to-t from-[#0F5C6E] via-[#38A3B8] to-[#9CE2EE] dark:from-[#2C8FA3] dark:via-[#6EE7F0] dark:to-[#E6F8FC]"
                : isListening
                ? "bg-gradient-to-t from-[#0F5C6E]/70 via-[#38A3B8] to-[#7CD4E3]"
                : "bg-[#38A3B8]/55"
            }`}
            style={{
              transform: "scaleY(0.14)",
              opacity: 0.4,
            }}
          />
        ))}
      </div>
    </div>
  );
}
