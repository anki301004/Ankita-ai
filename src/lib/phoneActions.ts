import type { ActionLink, QuickContact } from "../types";

export function sanitizePhoneNumber(raw: string): string {
  const trimmed = raw.trim();
  const hasPlus = trimmed.startsWith("+");
  const digits = trimmed.replace(/[^\d]/g, "");
  return hasPlus ? `+${digits}` : digits;
}

export function formatTime12h(hhmm: string): string {
  const [hStr, mStr] = hhmm.split(":");
  const h = Number(hStr);
  const m = Number(mStr);
  if (!Number.isFinite(h) || !Number.isFinite(m)) return hhmm;
  const period = h >= 12 ? "PM" : "AM";
  const h12 = h % 12 === 0 ? 12 : h % 12;
  return `${h12}:${String(m).padStart(2, "0")} ${period}`;
}

export function looksLikePhoneNumber(input: string): boolean {
  const digits = input.replace(/[^\d]/g, "");
  return digits.length >= 7 && digits.length <= 15 && /^[\d+\s\-()]+$/.test(input.trim());
}

const FAMILY_SYNONYM_GROUPS = [
  ["mom", "maa", "mummy", "mother", "mamma", "ammi", "ma"],
  ["dad", "papa", "father", "pitaji", "abbu", "baba", "bapu"],
  ["brother", "bhai", "bhaiya", "bro"],
  ["sister", "didi", "behen", "sis"],
];

function expandQueryTokens(term: string): string[] {
  const lower = term.trim().toLowerCase();
  const tokens = new Set([lower]);
  for (const group of FAMILY_SYNONYM_GROUPS) {
    if (group.includes(lower)) {
      for (const word of group) tokens.add(word);
    }
  }
  return [...tokens];
}

export function findContactByTarget(
  contacts: QuickContact[],
  target: string
): { name: string; phone: string } | null {
  const clean = target.trim();
  if (!clean) return null;

  if (looksLikePhoneNumber(clean)) {
    const phone = sanitizePhoneNumber(clean);
    return { name: phone, phone };
  }

  const expanded = expandQueryTokens(clean);
  for (const c of contacts) {
    const nameLower = c.name.trim().toLowerCase();
    const aliasTokens = c.alias
      .split(",")
      .map((a) => a.trim().toLowerCase())
      .filter(Boolean);
    const haystack = [nameLower, ...aliasTokens];
    if (
      expanded.some((tok) =>
        haystack.some((h) => h === tok || h.includes(tok) || tok.includes(h))
      )
    ) {
      return { name: c.name, phone: sanitizePhoneNumber(c.phone) };
    }
  }

  return null;
}

export function buildCallActionLinks(name: string, phone: string): ActionLink[] {
  const telPhone = sanitizePhoneNumber(phone);
  return [
    {
      label: `Call ${name} (${telPhone})`,
      url: `tel:${telPhone}`,
      description: "Opens your phone dialer ready to call",
      external: false,
    },
  ];
}

export function buildMessageActionLinks(
  name: string,
  phone: string,
  message: string,
  preferredChannel?: "sms" | "whatsapp"
): ActionLink[] {
  const cleanPhone = sanitizePhoneNumber(phone);
  const waDigits = cleanPhone.replace(/[^\d]/g, "");
  const waPhone = waDigits.length === 10 ? `91${waDigits}` : waDigits;
  const encoded = encodeURIComponent(message);

  const smsLink: ActionLink = {
    label: `Send SMS to ${name}`,
    url: `sms:${cleanPhone}?body=${encoded}`,
    description: message ? `"${message}"` : "Opens your SMS app",
    external: false,
  };

  const waLink: ActionLink = {
    label: `Send WhatsApp to ${name}`,
    url: `https://wa.me/${waPhone}?text=${encoded}`,
    description: message ? `Opens WhatsApp with your message` : "Opens WhatsApp chat",
    external: true,
  };

  return preferredChannel === "whatsapp" ? [waLink, smsLink] : [smsLink, waLink];
}

/**
 * Parses common English & Hinglish time strings into 24-hour "HH:MM".
 * Examples: "6 am", "06:30", "7:15 pm", "18:30", "subah 6 baje", "shaam 7:30 baje"
 */
export function parseTimeToHHMM(raw: string): string | null {
  const lower = raw.trim().toLowerCase();
  const isMorningHint = /\b(subah|morning|am)\b/.test(lower);
  const isEveningHint = /\b(shaam|raat|evening|night|dopahar|afternoon|pm)\b/.test(lower);

  const match = lower.match(/\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)?\b/);
  if (!match) return null;

  let hour = Number(match[1]);
  const minute = match[2] ? Number(match[2]) : 0;
  const mer = match[3] || (isEveningHint ? "pm" : isMorningHint ? "am" : "");

  if (minute < 0 || minute > 59 || hour < 0 || hour > 23) return null;

  if (mer === "pm" && hour >= 1 && hour <= 11) {
    hour += 12;
  } else if (mer === "am" && hour === 12) {
    hour = 0;
  } else if (!mer && isEveningHint && hour >= 1 && hour <= 11) {
    hour += 12;
  }

  return `${String(hour).padStart(2, "0")}:${String(minute).padStart(2, "0")}`;
}

export function computeNextAlarmTimestamp(hhmm: string, dayHint?: "today" | "tomorrow"): number {
  const [hStr, mStr] = hhmm.split(":");
  const h = Number(hStr);
  const m = Number(mStr);
  const now = new Date();
  const target = new Date(now);
  target.setHours(h, m, 0, 0);

  if (dayHint === "tomorrow") {
    target.setDate(target.getDate() + 1);
  } else if (target.getTime() <= now.getTime()) {
    target.setDate(target.getDate() + 1);
  }
  return target.getTime();
}

/**
 * Generates and downloads an .ics calendar event so Android/iOS native Calendar
 * rings even when the browser tab is closed.
 */
export function downloadIcsEvent(title: string, startTimeMs: number, repeatDaily = false): void {
  const toIcsDate = (ms: number) => {
    const d = new Date(ms);
    const pad = (n: number) => String(n).padStart(2, "0");
    return `${d.getUTCFullYear()}${pad(d.getUTCMonth() + 1)}${pad(d.getUTCDate())}T${pad(
      d.getUTCHours()
    )}${pad(d.getUTCMinutes())}${pad(d.getUTCSeconds())}Z`;
  };

  const escapeText = (s: string) =>
    s.replace(/\\/g, "\\\\").replace(/;/g, "\\;").replace(/,/g, "\\,").replace(/\n/g, " ");

  const lines = [
    "BEGIN:VCALENDAR",
    "VERSION:2.0",
    "PRODID:-//ANKITA//Study Assistant//EN",
    "BEGIN:VEVENT",
    `UID:ankita-${Date.now()}@local`,
    `DTSTAMP:${toIcsDate(Date.now())}`,
    `DTSTART:${toIcsDate(startTimeMs)}`,
    `DTEND:${toIcsDate(startTimeMs + 15 * 60 * 1000)}`,
    `SUMMARY:${escapeText(title)}`,
    ...(repeatDaily ? ["RRULE:FREQ=DAILY"] : []),
    "BEGIN:VALARM",
    "ACTION:DISPLAY",
    `DESCRIPTION:${escapeText(title)}`,
    "TRIGGER:-PT0M",
    "END:VALARM",
    "END:VEVENT",
    "END:VCALENDAR",
  ];

  const blob = new Blob([lines.join("\r\n")], { type: "text/calendar;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = `ankita-${title.toLowerCase().replace(/[^a-z0-9]+/g, "-").slice(0, 24) || "reminder"}.ics`;
  a.click();
  URL.revokeObjectURL(url);
}

/**
 * Plays a gentle synthesized bell/alarm tone via Web Audio API (no external audio files).
 */
export function playChime(repeatCount = 2): void {
  try {
    const AudioCtx =
      window.AudioContext ||
      (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!AudioCtx) return;

    const ctx = new AudioCtx();
    void ctx.resume().catch(() => undefined);

    const start = ctx.currentTime + 0.02;
    for (let r = 0; r < repeatCount; r++) {
      const base = start + r * 0.7;
      [660, 880].forEach((freq, idx) => {
        const osc = ctx.createOscillator();
        const gain = ctx.createGain();
        osc.type = "sine";
        osc.frequency.setValueAtTime(freq, base + idx * 0.16);

        gain.gain.setValueAtTime(0.0001, base + idx * 0.16);
        gain.gain.exponentialRampToValueAtTime(0.22, base + idx * 0.16 + 0.02);
        gain.gain.exponentialRampToValueAtTime(0.0001, base + idx * 0.16 + 0.35);

        osc.connect(gain);
        gain.connect(ctx.destination);

        osc.start(base + idx * 0.16);
        osc.stop(base + idx * 0.16 + 0.38);
      });
    }

    window.setTimeout(() => {
      void ctx.close().catch(() => undefined);
    }, repeatCount * 800 + 600);
  } catch {
    // Ignore autoplay errors on locked browsers
  }

  try {
    navigator.vibrate?.([200, 120, 200]);
  } catch {
    // Ignore vibrate errors on unsupported devices
  }
}

/**
 * Attempts to launch an app or native link (https://, tel:, sms:, mailto:)
 * synchronously inside a user gesture via a temporary anchor click (avoids window.open).
 * Always keep the clickable card as fallback in case the browser or iframe blocks it.
 */
export function tryAutoLaunchLink(link: ActionLink): boolean {
  const url = link.url.trim();
  const lower = url.toLowerCase();
  const allowed =
    lower.startsWith("https://") ||
    lower.startsWith("tel:") ||
    lower.startsWith("sms:") ||
    lower.startsWith("mailto:");
  if (!allowed) return false;

  try {
    const a = document.createElement("a");
    a.href = url;
    if (link.external !== false) {
      a.target = "_blank";
      a.rel = "noopener noreferrer";
    }
    a.style.display = "none";
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    return true;
  } catch {
    return false;
  }
}
