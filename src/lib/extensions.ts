export interface AssistantExtension {
  id:
    | "youtube"
    | "maps"
    | "google"
    | "gmail"
    | "calendar"
    | "drive"
    | "whatsapp"
    | "settings"
    | "device"
    | "live"
    | "image"
    | "research"
    | "docs"
    | "weather";
  handle: string;
  label: string;
  hint: string;
  example: string;
}

export const ASSISTANT_EXTENSIONS: AssistantExtension[] = [
  {
    id: "youtube",
    handle: "@YouTube",
    label: "YouTube",
    hint: "Search & play videos",
    example: "@YouTube lo-fi focus music",
  },
  {
    id: "maps",
    handle: "@Maps",
    label: "Google Maps",
    hint: "Search places or directions",
    example: "@Maps directions to airport",
  },
  {
    id: "google",
    handle: "@Google",
    label: "Google Search",
    hint: "Quick web search",
    example: "@Google latest space news",
  },
  {
    id: "gmail",
    handle: "@Gmail",
    label: "Gmail",
    hint: "Open inbox or compose draft",
    example: "@Gmail leave request tomorrow",
  },
  {
    id: "calendar",
    handle: "@Calendar",
    label: "Calendar",
    hint: "Open Google Calendar",
    example: "@Calendar",
  },
  {
    id: "drive",
    handle: "@Drive",
    label: "Google Drive",
    hint: "Open files in Drive",
    example: "@Drive",
  },
  {
    id: "whatsapp",
    handle: "@WhatsApp",
    label: "WhatsApp",
    hint: "Open WhatsApp with message",
    example: "@WhatsApp I will reach in 10 minutes",
  },
  {
    id: "settings",
    handle: "@Settings",
    label: "Phone Settings",
    hint: "Wi-Fi, Bluetooth, Display, Battery",
    example: "@Settings wifi",
  },
  {
    id: "device",
    handle: "@Device",
    label: "Device Status",
    hint: "Battery, RAM, network & phone link",
    example: "@Device",
  },
  {
    id: "live",
    handle: "@Live",
    label: "Talk Live",
    hint: "Start real-time voice & screen mode",
    example: "@Live",
  },
  {
    id: "image",
    handle: "@Image",
    label: "Create Image",
    hint: "Generate AI images with Flux or Anime",
    example: "@Image cyberpunk bike in rain",
  },
  {
    id: "research",
    handle: "@Research",
    label: "Deep Research",
    hint: "Multi-source live web report with citations",
    example: "@Research future of AI agents in 2026",
  },
  {
    id: "docs",
    handle: "@Docs",
    label: "Docs AI",
    hint: "Attach & analyze PDF, TXT, CSV, or code",
    example: "@Docs",
  },
  {
    id: "weather",
    handle: "@Weather",
    label: "Weather",
    hint: "Live forecast via web search",
    example: "@Weather Patna",
  },
];

/**
 * Returns matching @extensions when the composer starts with "@".
 */
export function filterExtensions(input: string): AssistantExtension[] {
  const match = input.match(/^@([a-zA-Z]*)$/);
  if (!match) return [];
  const q = match[1].toLowerCase();
  if (!q) return ASSISTANT_EXTENSIONS;
  return ASSISTANT_EXTENSIONS.filter(
    (ext) =>
      ext.id.startsWith(q) ||
      ext.label.toLowerCase().includes(q) ||
      ext.hint.toLowerCase().includes(q)
  );
}

export type ParsedExtensionCommand =
  | {
      kind: "url";
      ext: AssistantExtension;
      url: string;
      label: string;
      query: string;
    }
  | {
      kind: "settings";
      ext: AssistantExtension;
      panel: string;
    }
  | {
      kind: "device";
      ext: AssistantExtension;
    }
  | {
      kind: "live";
      ext: AssistantExtension;
    }
  | {
      kind: "image";
      ext: AssistantExtension;
      prompt: string;
    }
  | {
      kind: "research";
      ext: AssistantExtension;
      query: string;
    }
  | {
      kind: "docs";
      ext: AssistantExtension;
    }
  | {
      kind: "ai_rewrite";
      ext: AssistantExtension;
      prompt: string;
    };

const SETTINGS_PANEL_MAP: Record<string, string> = {
  wifi: "wifi",
  "wi-fi": "wifi",
  internet: "wifi",
  network: "wifi",
  bluetooth: "bluetooth",
  bt: "bluetooth",
  display: "display",
  brightness: "display",
  screen: "display",
  sound: "sound",
  volume: "sound",
  audio: "sound",
  battery: "battery",
  power: "battery",
  apps: "apps",
  app: "apps",
  notifications: "notifications",
  notification: "notifications",
  location: "location",
  gps: "location",
  accessibility: "accessibility",
  gesture: "accessibility",
  storage: "storage",
  space: "storage",
};

export function parseExtensionCommand(raw: string): ParsedExtensionCommand | null {
  const trimmed = raw.trim();
  const match = trimmed.match(/^@([a-zA-Z]+)(?:\s+([\s\S]*))?$/);
  if (!match) return null;

  const key = match[1].toLowerCase();
  const arg = (match[2] || "").trim();
  const ext = ASSISTANT_EXTENSIONS.find((e) => e.id === key);
  if (!ext) return null;

  switch (ext.id) {
    case "youtube": {
      const url = arg
        ? `https://www.youtube.com/results?search_query=${encodeURIComponent(arg)}`
        : "https://www.youtube.com";
      return {
        kind: "url",
        ext,
        url,
        label: arg ? `YouTube: ${arg}` : "Open YouTube",
        query: arg,
      };
    }
    case "maps": {
      const dirMatch = arg.match(/^(?:directions?\s+to|route\s+to|navigate\s+to|to)\s+(.+)$/i);
      if (dirMatch) {
        const dest = dirMatch[1].trim();
        return {
          kind: "url",
          ext,
          url: `https://www.google.com/maps/dir/?api=1&destination=${encodeURIComponent(dest)}`,
          label: `Directions: ${dest}`,
          query: dest,
        };
      }
      const url = arg
        ? `https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(arg)}`
        : "https://www.google.com/maps";
      return {
        kind: "url",
        ext,
        url,
        label: arg ? `Maps: ${arg}` : "Open Google Maps",
        query: arg,
      };
    }
    case "google": {
      const url = arg
        ? `https://www.google.com/search?q=${encodeURIComponent(arg)}`
        : "https://www.google.com";
      return {
        kind: "url",
        ext,
        url,
        label: arg ? `Google: ${arg}` : "Open Google Search",
        query: arg,
      };
    }
    case "gmail": {
      const url = arg
        ? `https://mail.google.com/mail/?view=cm&fs=1&su=${encodeURIComponent(arg.slice(0, 80))}&body=${encodeURIComponent(arg)}`
        : "https://mail.google.com/mail/u/0/#inbox";
      return {
        kind: "url",
        ext,
        url,
        label: arg ? "Compose in Gmail" : "Open Gmail Inbox",
        query: arg,
      };
    }
    case "calendar":
      return {
        kind: "url",
        ext,
        url: "https://calendar.google.com",
        label: "Open Google Calendar",
        query: arg,
      };
    case "drive":
      return {
        kind: "url",
        ext,
        url: "https://drive.google.com",
        label: "Open Google Drive",
        query: arg,
      };
    case "whatsapp": {
      const url = arg
        ? `https://wa.me/?text=${encodeURIComponent(arg)}`
        : "https://web.whatsapp.com";
      return {
        kind: "url",
        ext,
        url,
        label: arg ? "Send via WhatsApp" : "Open WhatsApp",
        query: arg,
      };
    }
    case "settings": {
      const cleaned = arg.toLowerCase().replace(/\s+settings?$/i, "").trim();
      const panel = SETTINGS_PANEL_MAP[cleaned] || "wifi";
      return { kind: "settings", ext, panel };
    }
    case "device":
      return { kind: "device", ext };
    case "live":
      return { kind: "live", ext };
    case "image":
      return { kind: "image", ext, prompt: arg };
    case "research":
      return { kind: "research", ext, query: arg };
    case "docs":
      return { kind: "docs", ext };
    case "weather":
      return {
        kind: "ai_rewrite",
        ext,
        prompt: arg
          ? `What is the current live weather forecast in ${arg}? Give temperature, conditions, and a brief practical tip.`
          : "What is the weather like today? Ask me which city if unknown.",
      };
  }
}
