import type {
  ActionLink,
  AppConnector,
  AutomationRoutine,
  NavTab,
  QuickContact,
} from "../types";
import {
  buildCallActionLinks,
  buildMessageActionLinks,
  findContactByTarget,
  formatTime12h,
  parseTimeToHHMM,
} from "./phoneActions";
import {
  calculateAgeOffline,
  calculateBmiOffline,
  convertUnitsOffline,
  STUDY_TIPS,
} from "./freeUtilities";
import { COMMAND_HELP_ITEMS, FREE_RESOURCES } from "./resources";

export type LocalCommandResult =
  | { handled: false }
  | {
      handled: true;
      reply: string;
      actionLinks?: ActionLink[];
      effect?:
        | { type: "timer_start"; minutes: number }
        | { type: "timer_pause" }
        | { type: "timer_reset" }
        | { type: "theme"; value: "light" | "dark" }
        | { type: "low_data"; value: boolean }
        | { type: "navigate"; tab: NavTab }
        | { type: "add_note"; text: string }
        | { type: "add_weak"; topic: string }
        | { type: "add_alarm"; time: string; label: string; repeatDaily: boolean }
        | { type: "add_reminder"; title: string; dueAt: number }
        | { type: "run_automation"; routineId: string; name: string }
        | { type: "read_last" }
        | { type: "stop_reading" }
        | { type: "copy_last" }
        | { type: "export_all" }
        | { type: "new_chat" }
        | { type: "add_memory"; text: string }
        | { type: "forget_memory"; query: string }
        | { type: "open_history"; tab: "history" | "memory" }
        | { type: "open_evolution"; tab: "briefing" | "rules" | "upgrades" }
        | { type: "free_define"; word: string }
        | { type: "free_wiki"; query: string; lang: "en" | "hi" }
        | { type: "free_weather"; city: string };
    };

/**
 * Safe recursive-descent arithmetic evaluator (no eval / new Function).
 * Supports +, -, *, /, parentheses, unary +/-, and "X% of Y".
 */
export function safeEvaluateMath(rawInput: string): number | null {
  let expr = rawInput.trim().toLowerCase();

  // Convert "X% of Y" to "(X/100)*Y"
  expr = expr.replace(
    /(\d+(?:\.\d+)?)\s*%\s*of\s*(\d+(?:\.\d+)?)/g,
    "(($1/100)*$2)"
  );
  // Convert trailing percent like "50%" -> "(50/100)"
  expr = expr.replace(/(\d+(?:\.\d+)?)\s*%/g, "($1/100)");
  // Replace 'x' multiplication only between numbers/parens
  expr = expr.replace(/(\d|\))\s*x\s*(\d|\()/g, "$1*$2");
  expr = expr.replace(/\s+/g, "");

  if (!expr || !/^[0-9+\-*/().]+$/.test(expr) || expr.length > 100) {
    return null;
  }

  let pos = 0;

  const peek = () => expr[pos] ?? "";
  const consume = () => expr[pos++] ?? "";

  function parseExpression(): number {
    let left = parseTerm();
    while (peek() === "+" || peek() === "-") {
      const op = consume();
      const right = parseTerm();
      left = op === "+" ? left + right : left - right;
    }
    return left;
  }

  function parseTerm(): number {
    let left = parseFactor();
    while (peek() === "*" || peek() === "/") {
      const op = consume();
      const right = parseFactor();
      if (op === "/") {
        if (right === 0) throw new Error("Division by zero");
        left = left / right;
      } else {
        left = left * right;
      }
    }
    return left;
  }

  function parseFactor(): number {
    if (peek() === "+") {
      consume();
      return parseFactor();
    }
    if (peek() === "-") {
      consume();
      return -parseFactor();
    }
    if (peek() === "(") {
      consume();
      const val = parseExpression();
      if (consume() !== ")") throw new Error("Unbalanced parenthesis");
      return val;
    }
    const start = pos;
    while (/[0-9.]/.test(peek())) consume();
    if (start === pos) throw new Error("Unexpected token");
    const num = Number(expr.slice(start, pos));
    if (!Number.isFinite(num)) throw new Error("Invalid number");
    return num;
  }

  try {
    const result = parseExpression();
    if (pos !== expr.length || !Number.isFinite(result)) return null;
    return Math.round(result * 1000000) / 1000000;
  } catch {
    return null;
  }
}

export function tryParseLocalCommand(
  rawMessage: string,
  contacts: QuickContact[] = [],
  apps: AppConnector[] = [],
  automations: AutomationRoutine[] = []
): LocalCommandResult {
  const original = rawMessage.trim();
  const clean = original.startsWith("/") ? original.slice(1).trim() : original;
  const lower = clean.toLowerCase();

  if (!clean) return { handled: false };

  // Run automation routine: "run morning study", "start night revision", or exact trigger phrase
  const runMatch = clean.match(/^(?:run|execute|trigger|activate|start\s+routine)\s+(.+)$/i);
  const routineCandidate = (runMatch ? runMatch[1] : clean).trim().toLowerCase();
  if (automations.length > 0 && routineCandidate) {
    const matchedRoutine = automations.find((r) => {
      const rName = r.name.toLowerCase();
      const rTrig = r.trigger.toLowerCase();
      if (runMatch) {
        return (
          rName === routineCandidate ||
          rTrig === routineCandidate ||
          rName.includes(routineCandidate) ||
          rTrig.includes(routineCandidate) ||
          routineCandidate.includes(rTrig)
        );
      }
      return rTrig === routineCandidate || rName === routineCandidate;
    });
    if (matchedRoutine) {
      return {
        handled: true,
        effect: {
          type: "run_automation",
          routineId: matchedRoutine.id,
          name: matchedRoutine.name,
        },
        reply: `Running automation **${matchedRoutine.name}** (${matchedRoutine.steps.length} step${matchedRoutine.steps.length === 1 ? "" : "s"}).`,
      };
    }
    if (runMatch) {
      return {
        handled: true,
        effect: { type: "navigate", tab: "tools" },
        reply: `I couldn't find a saved routine called **"${runMatch[1].trim()}"**. Check or create routines in **Tools → Automations**.`,
      };
    }
  }

  // Call command: "call mom", "phone dad", "dial 9876543210"
  const callMatch = clean.match(/^(?:call|phone|dial)\s+(.+)$/i);
  if (callMatch) {
    const target = callMatch[1].trim();
    const found = findContactByTarget(contacts, target);
    if (found) {
      return {
        handled: true,
        reply: `Ready to call **${found.name}** (${found.phone}). Tap the button below to open your phone dialer.`,
        actionLinks: buildCallActionLinks(found.name, found.phone),
      };
    }
    return {
      handled: true,
      effect: { type: "navigate", tab: "tools" },
      reply: `I don't have a saved phone number for **"${target}"** yet. Add them in **Tools → Phone & Alarms** (or say \`call 9876543210\` with a number).`,
    };
  }

  // SMS / Text / WhatsApp command:
  // e.g. "send sms to mom saying I reached safely", "sms dad I will be late", "whatsapp mom hello"
  const msgMatch = clean.match(
    /^(?:send\s+)?(sms|text|message|whatsapp|wa)\s+(?:to\s+)?([a-zA-Z0-9+\-()]+)(?:\s+(?:saying|that|msg|:|-)\s+|\s+)(.+)$/i
  );
  if (msgMatch) {
    const channelRaw = msgMatch[1].toLowerCase();
    const target = msgMatch[2].trim();
    const body = msgMatch[3].trim();
    const preferred =
      channelRaw === "whatsapp" || channelRaw === "wa" ? "whatsapp" : "sms";
    const found = findContactByTarget(contacts, target);
    if (found) {
      return {
        handled: true,
        reply: `Prepared your ${preferred === "whatsapp" ? "WhatsApp" : "SMS"} message for **${found.name}**:\n\n> ${body}\n\nTap a button below to open your messaging app and press Send.`,
        actionLinks: buildMessageActionLinks(found.name, found.phone, body, preferred),
      };
    }
    return {
      handled: true,
      effect: { type: "navigate", tab: "tools" },
      reply: `I don't have a saved phone number for **"${target}"** yet. Add them once in **Tools → Phone & Alarms** so you can text them with one command.`,
    };
  }

  // Alarm command: "set alarm for 6 am", "alarm 06:30 wake up", "set alarm 7 pm revision"
  const alarmMatch = clean.match(
    /^(?:set\s+(?:an\s+)?)?alarm\s+(?:for\s+|at\s+)?(.+)$/i
  );
  if (alarmMatch) {
    const rest = alarmMatch[1].trim();
    const parsedTime = parseTimeToHHMM(rest);
    if (parsedTime) {
      const labelClean = rest
        .replace(/\b(?:subah|morning|shaam|raat|evening|night|dopahar|afternoon)\b/gi, "")
        .replace(/\b\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)?\b/gi, "")
        .replace(/\b(?:baje|to|for|called|named|daily|every day)\b/gi, "")
        .trim();
      const repeatDaily = /\b(daily|every day|everyday)\b/i.test(rest);
      const label = labelClean || "Study Alarm";
      return {
        handled: true,
        effect: { type: "add_alarm", time: parsedTime, label, repeatDaily },
        reply: `Alarm set for **${formatTime12h(parsedTime)}** — **${label}**${repeatDaily ? " (daily)" : ""}.\n\nKeep this tab open for the in-app ringing bell, or open **Tools → Phone & Alarms** to export it to your phone's Clock/Calendar app so it rings even when closed.`,
      };
    }
  }

  // Reminder command (relative): "remind me in 15 minutes to drink water"
  const remindRelMatch = clean.match(
    /^remind(?:\s+me)?\s+in\s+(\d{1,3})\s*(m|min|mins|minute|minutes|h|hr|hrs|hour|hours)\s+(?:to\s+|about\s+)?(.+)$/i
  );
  if (remindRelMatch) {
    const amount = Math.max(1, Number(remindRelMatch[1]));
    const unit = remindRelMatch[2].toLowerCase();
    const title = remindRelMatch[3].trim();
    const ms = unit.startsWith("h") ? amount * 60 * 60 * 1000 : amount * 60 * 1000;
    const dueAt = Date.now() + ms;
    const timeLabel = new Date(dueAt).toLocaleTimeString([], {
      hour: "2-digit",
      minute: "2-digit",
    });
    return {
      handled: true,
      effect: { type: "add_reminder", title, dueAt },
      reply: `Reminder set for **${timeLabel}**: **${title}**.\n\nYou can manage it or save it to your phone's native Calendar in **Tools → Phone & Alarms**.`,
    };
  }

  // Reminder command (clock time): "remind me at 6 pm to revise Physics"
  const remindAtMatch = clean.match(
    /^remind(?:\s+me)?\s+(?:(tomorrow|today)\s+)?at\s+(\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)?)\s+(?:to\s+|about\s+)?(.+)$/i
  );
  if (remindAtMatch) {
    const dayHint = remindAtMatch[1]?.toLowerCase() === "tomorrow" ? "tomorrow" : "today";
    const parsedTime = parseTimeToHHMM(remindAtMatch[2]);
    const title = remindAtMatch[3].trim();
    if (parsedTime && title) {
      const [hStr, mStr] = parsedTime.split(":");
      const target = new Date();
      target.setHours(Number(hStr), Number(mStr), 0, 0);
      if (dayHint === "tomorrow" || target.getTime() <= Date.now()) {
        target.setDate(target.getDate() + 1);
      }
      const whenLabel = target.toLocaleString([], {
        weekday: "short",
        hour: "2-digit",
        minute: "2-digit",
      });
      return {
        handled: true,
        effect: { type: "add_reminder", title, dueAt: target.getTime() },
        reply: `Reminder set for **${whenLabel}**: **${title}**.\n\nYou can also add it to your phone's Calendar app from **Tools → Phone & Alarms**.`,
      };
    }
  }

  // Help directory
  if (lower === "help" || lower === "commands" || lower === "cmd") {
    const lines = COMMAND_HELP_ITEMS.map(
      (item) => `- \`${item.command}\` — ${item.description}`
    ).join("\n");
    return {
      handled: true,
      reply: `These instant commands work right in your browser (zero data used):\n\n${lines}\n\nNote: Web apps use one-tap native links (\`tel:\`, \`sms:\`, \`.ics\`) to call, message, and save phone alarms safely. OS hardware toggles (Wi-Fi, brightness, flashlight) still require your phone's quick settings.\n\n**Next step:** Save Mom or Dad in **Tools → Phone & Alarms**, then try \`call mom\` or \`set alarm 6 am\`.`,
    };
  }

  // Timer commands
  const timerMatch = lower.match(
    /^(?:start\s+)?(?:focus\s+)?timer(?:\s+for)?\s+(\d{1,3})\s*(?:m|min|mins|minute|minutes)?$/
  );
  if (timerMatch) {
    const mins = Math.max(1, Math.min(180, Number(timerMatch[1])));
    return {
      handled: true,
      effect: { type: "timer_start", minutes: mins },
      reply: `Focus timer started for **${mins} minute${mins === 1 ? "" : "s"}**. You can track it in the sidebar or header.\n\n**Next step:** Put your phone on Do Not Disturb and pick one small task to finish before the timer rings.`,
    };
  }
  if (lower === "pause timer" || lower === "timer pause") {
    return {
      handled: true,
      effect: { type: "timer_pause" },
      reply: `Timer paused. Resume whenever you're ready.`,
    };
  }
  if (lower === "stop timer" || lower === "reset timer" || lower === "clear timer") {
    return {
      handled: true,
      effect: { type: "timer_reset" },
      reply: `Timer reset.`,
    };
  }

  // Theme commands
  if (lower === "dark" || lower === "dark mode" || lower === "theme dark") {
    return {
      handled: true,
      effect: { type: "theme", value: "dark" },
      reply: `Switched to **dark mode** for comfortable low-light reading.`,
    };
  }
  if (lower === "light" || lower === "light mode" || lower === "theme light") {
    return {
      handled: true,
      effect: { type: "theme", value: "light" },
      reply: `Switched to **light mode** for clear daylight readability.`,
    };
  }

  // Low-data mode
  if (lower === "low data" || lower === "low data on" || lower === "save data") {
    return {
      handled: true,
      effect: { type: "low_data", value: true },
      reply: `**Low-data mode is ON.** Ankita will keep replies extra crisp and lightweight to save mobile data.`,
    };
  }
  if (lower === "low data off" || lower === "normal mode") {
    return {
      handled: true,
      effect: { type: "low_data", value: false },
      reply: `**Low-data mode is OFF.** Back to standard concise replies.`,
    };
  }

  // Navigation commands
  if (lower === "revision" || lower === "flashcards" || lower === "open revision") {
    return {
      handled: true,
      effect: { type: "navigate", tab: "revision" },
      reply: `Opened **Revision** (flashcards & weak topics).`,
    };
  }
  if (lower === "open timetable" || lower === "timetable" || lower === "schedule") {
    return {
      handled: true,
      effect: { type: "navigate", tab: "timetable" },
      reply: `Opened your **Timetable**.`,
    };
  }
  if (lower === "tools" || lower === "resources" || lower === "open tools") {
    return {
      handled: true,
      effect: { type: "navigate", tab: "tools" },
      reply: `Opened **Tools & Free Resources**.`,
    };
  }

  // Voice & clipboard
  if (lower === "read" || lower === "read aloud" || lower === "speak") {
    return {
      handled: true,
      effect: { type: "read_last" },
      reply: `Reading my previous reply aloud. Say or type \`stop reading\` anytime.`,
    };
  }
  if (lower === "stop reading" || lower === "stop speaking" || lower === "mute") {
    return {
      handled: true,
      effect: { type: "stop_reading" },
      reply: `Stopped reading aloud.`,
    };
  }
  if (lower === "copy" || lower === "copy last") {
    return {
      handled: true,
      effect: { type: "copy_last" },
      reply: `Copied the previous reply to your clipboard.`,
    };
  }

  // Export & new chat
  if (lower === "export" || lower === "export notes" || lower === "download notes") {
    return {
      handled: true,
      effect: { type: "export_all" },
      reply: `Downloaded your study notes and chat summary as a lightweight \`.txt\` file you can read offline anytime.`,
    };
  }
  if (lower === "new chat" || lower === "clear chat" || lower === "reset chat") {
    return {
      handled: true,
      effect: { type: "new_chat" },
      reply: `Started a fresh chat.`,
    };
  }

  // Chat history & saved memory manager commands
  if (lower === "history" || lower === "chats" || lower === "saved chats" || lower === "chat history") {
    return {
      handled: true,
      effect: { type: "open_history", tab: "history" },
      reply: `Opened **Chat History** where you can switch, search, rename, or delete saved chats.`,
    };
  }
  if (lower === "memories" || lower === "memory" || lower === "show memory" || lower === "saved memories") {
    return {
      handled: true,
      effect: { type: "open_history", tab: "memory" },
      reply: `Opened **Saved Memories** where you can view, edit, delete, or back up what Ankita remembers.`,
    };
  }
  if (
    lower === "jarvis" ||
    lower === "jarvis mode" ||
    lower === "briefing" ||
    lower === "daily briefing" ||
    lower === "core" ||
    lower === "ankita core"
  ) {
    return {
      handled: true,
      effect: { type: "open_evolution", tab: "briefing" },
      reply: `Opened **Ankita Core** — your independent JARVIS briefing, autonomous mode controls, and self-improvement hub.`,
    };
  }
  if (
    lower === "evolve" ||
    lower === "self improve" ||
    lower === "improve yourself" ||
    lower === "upgrade yourself"
  ) {
    return {
      handled: true,
      effect: { type: "open_evolution", tab: "upgrades" },
      reply: `Opened **Ankita Core → Upgrades**. Tap **Scan & Improve** to let Ankita analyze your workflow and propose upgrades.`,
    };
  }
  if (
    lower === "learned rules" ||
    lower === "what have you learned" ||
    lower === "rules"
  ) {
    return {
      handled: true,
      effect: { type: "open_evolution", tab: "rules" },
      reply: `Opened **Learned Rules** where you can inspect, toggle, edit, or reset everything Ankita has learned.`,
    };
  }

  // Long-term AI memory: "remember I prefer short Hinglish answers"
  const rememberMatch = clean.match(/^(?:remember(?:\s+that)?|save\s+memory)\s+(.+)$/i);
  if (rememberMatch) {
    const fact = rememberMatch[1].trim();
    if (fact) {
      return {
        handled: true,
        effect: { type: "add_memory", text: fact },
        reply: `Saved to memory: **"${fact}"**\n\nI'll keep this in mind across all specialists and Live Voice. Type \`memories\` to edit or delete anytime.`,
      };
    }
  }

  // Forget saved memory: "forget Hinglish"
  const forgetMatch = clean.match(/^(?:forget(?:\s+about)?|delete\s+memory)\s+(.+)$/i);
  if (forgetMatch) {
    const query = forgetMatch[1].trim();
    if (query) {
      return {
        handled: true,
        effect: { type: "forget_memory", query },
        reply: `Checking saved memories matching **"${query}"**...`,
      };
    }
  }

  // Quick note
  const noteMatch = clean.match(/^(?:note|save note)\s+(.+)$/i);
  if (noteMatch) {
    const noteText = noteMatch[1].trim();
    if (noteText) {
      return {
        handled: true,
        effect: { type: "add_note", text: noteText },
        reply: `Saved note offline: **"${noteText}"**\n\nYou can view all saved notes in the **Tools** tab.`,
      };
    }
  }

  // Weak topic
  const weakMatch = clean.match(/^(?:weak|add weak|weak topic)\s+(.+)$/i);
  if (weakMatch) {
    const topicText = weakMatch[1].trim();
    if (topicText) {
      return {
        handled: true,
        effect: { type: "add_weak", topic: topicText },
        reply: `Added **"${topicText}"** to your Weak Topics tracker. I'll keep it in mind for quick revision.\n\n**Next step:** Open the **Revision** tab and review one key formula or idea from this topic for 5 minutes.`,
      };
    }
  }

  // Calculator
  const calcMatch = clean.match(/^(?:calc|calculate|math|=)\s+(.+)$/i);
  if (calcMatch) {
    const result = safeEvaluateMath(calcMatch[1]);
    if (result !== null) {
      return {
        handled: true,
        reply: `\`${calcMatch[1].trim()}\` = **${result}**\n\n*(Calculated offline — zero data used.)*`,
      };
    }
  }

  // Direct pure arithmetic like "15% of 480" or "24 * 12"
  if (/^[\d\s+\-*/().%x]+(?:\s+of\s+[\d.]+)?$/i.test(clean) && /[\+\-*/%x]|of/i.test(clean)) {
    const result = safeEvaluateMath(clean);
    if (result !== null) {
      return {
        handled: true,
        reply: `\`${clean}\` = **${result}**\n\n*(Calculated offline — zero data used.)*`,
      };
    }
  }

  // Free Dictionary lookup (zero AI quota): "define photosynthesis", "meaning ubiquitous"
  const defineMatch = clean.match(/^(?:define|meaning\s+of|meaning|dict|dictionary)\s+(.+)$/i);
  if (defineMatch) {
    const word = defineMatch[1].trim();
    if (word) {
      return {
        handled: true,
        effect: { type: "free_define", word },
        reply: `Looking up **${word}** in the free dictionary...`,
      };
    }
  }

  // Free Wikipedia summary (zero AI quota): "wiki Nalanda University", "wiki hi बिहार"
  const wikiMatch = clean.match(/^(?:wiki|wikipedia)\s+(?:(hi|en)\s+)?(.+)$/i);
  if (wikiMatch) {
    const langHint = wikiMatch[1]?.toLowerCase() === "hi" ? "hi" : "en";
    const query = wikiMatch[2].trim();
    if (query) {
      return {
        handled: true,
        effect: { type: "free_wiki", query, lang: langHint },
        reply: `Fetching Wikipedia summary for **${query}**...`,
      };
    }
  }

  // Free Weather lookup via Open-Meteo (zero AI quota): "weather", "weather Gaya", "mausam Patna"
  const weatherMatch = clean.match(/^(?:weather|mausam)(?:\s+(?:in|of|at|for))?(?:\s+(.+))?$/i);
  if (weatherMatch) {
    const city = weatherMatch[1]?.trim() || "Gaya";
    return {
      handled: true,
      effect: { type: "free_weather", city },
      reply: `Checking live weather for **${city}**...`,
    };
  }

  // Offline Unit Converter: "convert 5 km to m", "100 c to f"
  const convertMatch = clean.match(
    /^(?:convert\s+)?(-?\d+(?:\.\d+)?)\s*(°?[a-zA-Z]+)\s+(?:to|in|into)\s+(°?[a-zA-Z]+)$/i
  );
  if (convertMatch) {
    const converted = convertUnitsOffline(
      Number(convertMatch[1]),
      convertMatch[2],
      convertMatch[3]
    );
    if (converted) {
      return {
        handled: true,
        reply: `**${converted.formatted}**\n\n*(Converted offline — zero data used.)*`,
      };
    }
  }

  // Offline Exam Marks Percentage: "marks 425/500", "marks 425 out of 500"
  const marksMatch = clean.match(
    /^(?:marks|score|percent(?:age)?)\s+(\d+(?:\.\d+)?)\s*(?:\/|out\s+of|of)\s*(\d+(?:\.\d+)?)$/i
  );
  if (marksMatch) {
    const obtained = Number(marksMatch[1]);
    const total = Number(marksMatch[2]);
    if (total > 0 && Number.isFinite(obtained) && Number.isFinite(total)) {
      const pct = Math.round((obtained / total) * 10000) / 100;
      const division =
        pct >= 75 ? "Distinction" : pct >= 60 ? "First Division" : pct >= 45 ? "Second Division" : pct >= 33 ? "Pass" : "Needs improvement";
      return {
        handled: true,
        reply: `**${obtained} / ${total}** = **${pct}%** (${division})\n\n*(Calculated offline — zero data used.)*`,
      };
    }
  }

  // Offline Age Calculator: "age 2006-05-14"
  const ageMatch = clean.match(/^age\s+(\d{4}-\d{2}-\d{2})$/i);
  if (ageMatch) {
    const age = calculateAgeOffline(ageMatch[1]);
    if (age) {
      return {
        handled: true,
        reply: `Age: **${age.years} years, ${age.months} months, ${age.days} days** *(as of today)*\n\n*(Calculated offline — zero data used.)*`,
      };
    }
    return {
      handled: true,
      reply: `Please use format \`age YYYY-MM-DD\` (example: \`age 2006-05-14\`).`,
    };
  }

  // Offline BMI Calculator: "bmi 60 170"
  const bmiMatch = clean.match(/^bmi\s+(\d+(?:\.\d+)?)\s+(\d+(?:\.\d+)?)$/i);
  if (bmiMatch) {
    const bmi = calculateBmiOffline(Number(bmiMatch[1]), Number(bmiMatch[2]));
    if (bmi) {
      return {
        handled: true,
        reply: `BMI: **${bmi.bmi}** (${bmi.category})\n\n*General information only — consult a qualified doctor for personal health advice.*`,
      };
    }
  }

  // Offline Date / Time / Coin / Dice / Study Tip
  if (lower === "date" || lower === "time" || lower === "today" || lower === "aaj ki date") {
    const now = new Date();
    const formattedDate = now.toLocaleDateString("en-IN", {
      weekday: "long",
      day: "numeric",
      month: "long",
      year: "numeric",
    });
    const formattedTime = now.toLocaleTimeString("en-IN", {
      hour: "2-digit",
      minute: "2-digit",
    });
    return {
      handled: true,
      reply: `**${formattedDate}** · **${formattedTime}**\n\n*(Read locally from your device — zero data used.)*`,
    };
  }
  if (lower === "coin" || lower === "flip coin" || lower === "toss" || lower === "flip a coin") {
    const side = Math.random() < 0.5 ? "Heads" : "Tails";
    return {
      handled: true,
      reply: `Coin toss: **${side}** *(offline)*`,
    };
  }
  if (lower === "dice" || lower === "roll dice" || lower === "roll a dice") {
    const roll = Math.floor(Math.random() * 6) + 1;
    return {
      handled: true,
      reply: `Dice roll: **${roll}** *(offline)*`,
    };
  }
  if (lower === "study tip" || lower === "focus tip" || lower === "tip") {
    const picked = STUDY_TIPS[Math.floor(Math.random() * STUDY_TIPS.length)];
    return {
      handled: true,
      reply: `**${picked.title}**\n\n${picked.tip}\n\n**Next step:** Try this technique for the next 10 minutes on one small topic.`,
    };
  }

  // Google Maps search / directions command
  const mapsMatch = clean.match(
    /^(?:open\s+maps?\s+(?:for\s+|to\s+)?|directions?\s+to\s+|navigate\s+to\s+|route\s+to\s+)(.+)$/i
  );
  if (mapsMatch) {
    const place = mapsMatch[1].trim();
    if (place) {
      const mapsUrl = `https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(place)}`;
      return {
        handled: true,
        reply: `Ready to open **Google Maps** for **${place}**. Tap below to view routes or directions.`,
        actionLinks: [
          {
            label: `Maps: ${place}`,
            url: mapsUrl,
            description: "Opens Google Maps on your phone or browser",
            external: true,
          },
        ],
      };
    }
  }

  // Email draft command: "email someone@example.com" or "email someone@example.com about Leave"
  const emailMatch = clean.match(
    /^(?:email|mail)\s+([^\s@]+@[^\s@]+\.[^\s@]+)(?:\s+(?:about|subject|:)\s+(.+))?$/i
  );
  if (emailMatch) {
    const addr = emailMatch[1].trim();
    const subject = emailMatch[2]?.trim() || "";
    const mailtoUrl = `mailto:${encodeURIComponent(addr)}${
      subject ? `?subject=${encodeURIComponent(subject)}` : ""
    }`;
    return {
      handled: true,
      reply: `Prepared an email draft to **${addr}**${subject ? ` (Subject: **${subject}**)` : ""}. Tap below to open your mail app.`,
      actionLinks: [
        {
          label: `Email ${addr}`,
          url: mailtoUrl,
          description: "Opens your default email app",
          external: false,
        },
      ],
    };
  }

  // Open connected phone apps or free study portals (no window.open — returns clickable link cards)
  const openMatch = lower.match(/^(?:open|launch|go to)\s+(.+)$/);
  if (openMatch) {
    const target = openMatch[1].trim();
    const matchedApps = apps.filter(
      (app) =>
        app.keywords.some((kw) => target.includes(kw) || kw.includes(target)) ||
        app.name.toLowerCase().includes(target)
    );
    const matchedResources = FREE_RESOURCES.filter(
      (res) =>
        res.keywords.some((kw) => target.includes(kw) || kw.includes(target)) ||
        res.name.toLowerCase().includes(target)
    );

    const combinedLinks: ActionLink[] = [];
    const seenUrls = new Set<string>();

    for (const app of matchedApps) {
      if (!seenUrls.has(app.url)) {
        seenUrls.add(app.url);
        combinedLinks.push({
          label: app.name,
          url: app.url,
          description: `${app.description} · ${app.category}`,
          external: app.external,
        });
      }
    }
    for (const r of matchedResources) {
      if (!seenUrls.has(r.url)) {
        seenUrls.add(r.url);
        combinedLinks.push({
          label: r.name,
          url: r.url,
          description: `${r.description} · ${r.bandwidth}`,
          external: true,
        });
      }
    }

    if (combinedLinks.length > 0) {
      return {
        handled: true,
        reply: `Here ${combinedLinks.length === 1 ? "is the link" : "are the links"} for **${openMatch[1].trim()}**. Tap below to open it on your device.`,
        actionLinks: combinedLinks.slice(0, 3),
      };
    }
  }

  return { handled: false };
}
