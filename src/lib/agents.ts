import type { AgentId, StudyMode } from "../types";

export interface AgentStarter {
  title: string;
  prompt: string;
  mode?: StudyMode;
}

export interface AgentDefinition {
  id: AgentId;
  name: string;
  shortLabel: string;
  tagline: string;
  mention: string;
  aliases: string[];
  placeholder: string;
  starters: AgentStarter[];
}

export const AI_AGENTS: AgentDefinition[] = [
  {
    id: "general",
    name: "Ankita General",
    shortLabel: "All-Rounder",
    tagline: "Everyday answers, planning, tasks, and quick decisions for anyone.",
    mention: "@general",
    aliases: ["general", "all", "ankita", "assistant"],
    placeholder: "Ask anything across work, life, tech, or study — or type @ to switch agent",
    starters: [
      {
        title: "Solve an everyday problem",
        prompt: "Give me a simple weekly checklist to organize my home, work, and savings",
      },
      {
        title: "Compare two options clearly",
        prompt: "Compare buying a second-hand laptop vs a budget tablet in a table under ₹20,000",
      },
      {
        title: "Use multiple agents together",
        prompt: "@team plan a small online tiffin service launch with budget, marketing, and daily routine",
      },
      {
        title: "Draft any message fast",
        prompt: "@writer write a polite WhatsApp message asking a landlord to fix a water leak",
      },
      {
        title: "Fix a tech or code issue",
        prompt: "@code explain why my Android phone storage fills up fast and how to free space safely",
      },
      {
        title: "Learn any concept simply",
        prompt: "@tutor learn how UPI payments work behind the scenes in simple Hinglish",
        mode: "learn",
      },
    ],
  },
  {
    id: "team",
    name: "Multi-Agent Team",
    shortLabel: "Team",
    tagline: "Coordinates Planner, Researcher, Builder, Critic, and Action specialists in one run.",
    mention: "@team",
    aliases: ["team", "multi", "crew", "auto"],
    placeholder: "Describe a big goal and the agent team will divide & solve it...",
    starters: [
      {
        title: "Launch a small local business",
        prompt: "Plan launching a small coaching or photocopy shop near a college in Bihar with ₹25,000",
      },
      {
        title: "Build a website or app",
        prompt: "Design a free portfolio website plan for a freelancer: pages, stack, copy, and launch steps",
      },
      {
        title: "Career switch roadmap",
        prompt: "Create a 90-day roadmap to transition into digital marketing using only free resources",
      },
      {
        title: "Trip & budget planner",
        prompt: "Plan a 3-day budget trip from Gaya to Varanasi with itinerary, train options, and cost table",
      },
    ],
  },
  {
    id: "tutor",
    name: "Tutor & Exams",
    shortLabel: "Tutor",
    tagline: "Concept mastery, quizzes, timetables, revision sheets, and India/Bihar exams.",
    mention: "@tutor",
    aliases: ["tutor", "study", "teacher", "exam"],
    placeholder: "Ask a concept, exam doubt, or topic to quiz...",
    starters: [
      {
        title: "Learn a concept simply",
        prompt: "learn Ohm's Law in simple Hinglish",
        mode: "learn",
      },
      {
        title: "Take a 5-question quiz",
        prompt: "quiz Indian Constitution Fundamental Rights",
        mode: "quiz",
      },
      {
        title: "Build a daily timetable",
        prompt: "plan a realistic 4-hour daily study timetable",
        mode: "plan",
      },
      {
        title: "Solve a doubt step by step",
        prompt: "doubt how to find compound interest on Rs 2000 at 10% for 2 years",
        mode: "doubt",
      },
    ],
  },
  {
    id: "coder",
    name: "Code & Tech",
    shortLabel: "Code",
    tagline: "Programming, debugging, web apps, SQL, Excel formulas, and tech troubleshooting.",
    mention: "@code",
    aliases: ["code", "coder", "dev", "tech", "debug"],
    placeholder: "Paste code, an error, an Excel formula, or a tech question...",
    starters: [
      {
        title: "Write clean working code",
        prompt: "Write a simple Python script to rename all photos in a folder by date",
      },
      {
        title: "Explain & fix a bug",
        prompt: "Explain common reasons for 'Cannot read properties of undefined' in JavaScript with fixes",
      },
      {
        title: "Excel / Sheets formula",
        prompt: "Give me a Google Sheets formula to track monthly income, expenses, and savings %",
      },
      {
        title: "Learn SQL basics fast",
        prompt: "Teach me SELECT, WHERE, GROUP BY, and JOIN with a simple shop sales table",
      },
    ],
  },
  {
    id: "business",
    name: "Business & Ideas",
    shortLabel: "Business",
    tagline: "Startup ideas, local shops, pricing, sales scripts, marketing, and operations.",
    mention: "@business",
    aliases: ["business", "biz", "startup", "marketing", "sales"],
    placeholder: "Ask about business ideas, pricing, ads, customers, or growth...",
    starters: [
      {
        title: "Low-budget business ideas",
        prompt: "Suggest 5 practical low-investment business ideas for a Tier-2 city in India",
      },
      {
        title: "WhatsApp sales copy",
        prompt: "Write a short WhatsApp Business catalog description for a homemade pickle brand",
      },
      {
        title: "Pricing & profit plan",
        prompt: "Help me price a service with ₹400 cost so I keep a healthy margin and attract buyers",
      },
      {
        title: "30-day social media plan",
        prompt: "Make a simple 30-day Instagram & YouTube Shorts plan for a local mobile repair shop",
      },
    ],
  },
  {
    id: "writer",
    name: "Writer & Comms",
    shortLabel: "Writer",
    tagline: "Emails, resumes, applications, social posts, scripts, and English ↔ Hindi rewriting.",
    mention: "@writer",
    aliases: ["writer", "write", "email", "resume", "copy"],
    placeholder: "Ask me to draft, rewrite, shorten, or translate anything...",
    starters: [
      {
        title: "Polish a resume summary",
        prompt: "Write a clean 3-line resume summary for a fresher looking for an office or support role",
      },
      {
        title: "Professional email",
        prompt: "Draft a short follow-up email after a job interview in polite, simple English",
      },
      {
        title: "Hindi / Hinglish rewrite",
        prompt: "Rewrite this message in polite formal Hindi: 'Please send the updated bill by tomorrow.'",
      },
      {
        title: "YouTube script hook",
        prompt: "Write 3 engaging 15-second video hooks for a reel about saving money on mobile data",
      },
    ],
  },
  {
    id: "finance",
    name: "Money & Planning",
    shortLabel: "Money",
    tagline: "Budgets, savings targets, expense tracking, and basic business bookkeeping (general info).",
    mention: "@money",
    aliases: ["money", "finance", "budget", "savings"],
    placeholder: "Ask about monthly budgets, savings plans, or cost breakdowns...",
    starters: [
      {
        title: "50/30/20 monthly budget",
        prompt: "Create a realistic monthly budget table for a ₹15,000 income in a small Indian city",
      },
      {
        title: "Emergency fund plan",
        prompt: "How can I build a ₹30,000 emergency fund slowly starting with ₹1,500 per month?",
      },
      {
        title: "Simple shop ledger",
        prompt: "Design a free daily cashbook format for a small kirana or stationery shop",
      },
      {
        title: "Compare savings options",
        prompt: "Compare FD, RD, and PPF in simple terms in a table (general info only)",
      },
    ],
  },
  {
    id: "researcher",
    name: "Research & Facts",
    shortLabel: "Research",
    tagline: "Fact-checking, live web summaries, side-by-side comparisons, and pros/cons.",
    mention: "@research",
    aliases: ["research", "researcher", "facts", "compare", "web"],
    placeholder: "Ask to research, compare, summarize a link, or verify live info...",
    starters: [
      {
        title: "Compare tools side by side",
        prompt: "Compare Canva Free, Figma Free, and Photopea for making posters and thumbnails",
      },
      {
        title: "Verify live information",
        prompt: "What are the latest free Indian government digital skill portals to know about?",
      },
      {
        title: "Pros & cons breakdown",
        prompt: "Give an honest pros and cons table of freelancing vs a full-time office job",
      },
      {
        title: "Summarize any webpage",
        prompt: "Paste any public link here and ask me to summarize the key points cleanly",
      },
    ],
  },
  {
    id: "wellness",
    name: "Health & Habits",
    shortLabel: "Habits",
    tagline: "Daily routines, simple home workouts, Indian meal ideas, sleep, and focus habits.",
    mention: "@health",
    aliases: ["health", "wellness", "habits", "fitness", "routine"],
    placeholder: "Ask about routines, sleep, energy, home fitness, or meal planning...",
    starters: [
      {
        title: "Balanced Indian meal plan",
        prompt: "Suggest a low-budget high-protein vegetarian Indian day meal plan (general info)",
      },
      {
        title: "20-min home workout",
        prompt: "Give me a beginner no-equipment 20-minute daily workout routine at home",
      },
      {
        title: "Fix late-night sleep",
        prompt: "Build a practical 7-day habit reset to sleep before 11 PM and wake up fresh",
      },
      {
        title: "Beat phone distraction",
        prompt: "Suggest 5 realistic phone habits to cut doomscrolling in half starting today",
      },
    ],
  },
];

export function getAgentById(id?: string): AgentDefinition {
  return AI_AGENTS.find((a) => a.id === id) ?? AI_AGENTS[0];
}

export function detectAgentMention(message: string): AgentId | null {
  const match = message.trim().match(/^@([a-zA-Z]+)(?:\s|$)/);
  if (!match) return null;
  const tag = match[1].toLowerCase();
  const found = AI_AGENTS.find(
    (a) => a.id === tag || a.aliases.includes(tag)
  );
  return found ? found.id : null;
}

export interface AgentRecommendation {
  agentId: AgentId;
  confidence: "high" | "medium";
  reason: string;
}

const AGENT_SIGNAL_RULES: Array<{
  id: Exclude<AgentId, "general" | "team">;
  reason: string;
  strong: RegExp[];
  weak: RegExp[];
}> = [
  {
    id: "coder",
    reason: "code, formula, or tech troubleshooting detected",
    strong: [
      /\b(python|javascript|typescript|react|node\.?js|express|html|css|sql|postgres|mysql|sqlite|api|json|regex|git|github|docker|linux|bash|powershell|c\+\+|java|kotlin|flutter|dart|php|debug|stack\s*trace|syntax\s*error|typeerror|undefined|null\s*pointer|algorithm|leetcode|excel\s*formula|google\s*sheets\s*formula|vlookup|xlookup|macro)\b/i,
      /```/,
    ],
    weak: [
      /\b(code|coding|program|script|bug|error|app|website|software|database|server|hosting|deploy|laptop|android|storage|wifi|router|formula)\b/i,
    ],
  },
  {
    id: "business",
    reason: "business, sales, or marketing goal detected",
    strong: [
      /\b(business\s*plan|business\s*idea|startup|marketing|sales\s*copy|whatsapp\s*business|instagram\s*ads|facebook\s*ads|customer|pricing|profit\s*margin|dukaan|shop\s*plan|franchise|gst|udyam|wholesale|retail|supplier|inventory|brand|pitch\s*deck|catalog|monetize|freelanc\w*)\b/i,
    ],
    weak: [
      /\b(business|shop|store|sell|selling|buyers|clients|agency|service|launch|growth|revenue|vyapar|orders|delivery)\b/i,
    ],
  },
  {
    id: "finance",
    reason: "budget, savings, or money planning detected",
    strong: [
      /\b(budget|savings?\s*plan|emergency\s*fund|bookkeeping|cashbook|ledger|expense\s*track\w*|emi|sip|mutual\s*fund|ppf|fd|rd|fixed\s*deposit|interest\s*rate|loan|income\s*tax|itr|balance\s*sheet|cash\s*flow|50\/30\/20|roi|break[\s-]*even)\b/i,
    ],
    weak: [
      /\b(money|rupees?|rs\.?|₹|inr|salary|income|expenses?|save|saving|invest|profit|loss|debt|kharch|bachat|hisab|cost)\b/i,
    ],
  },
  {
    id: "writer",
    reason: "writing, editing, or translation request detected",
    strong: [
      /\b(email|resume|cv|cover\s*letter|application|leave\s*letter|essay|speech|caption|bio|script|reel\s*hook|youtube\s*script|story|poem|rewrite|proofread|paraphrase|translate|translation|draft\s+(?:a|an|the|my)|grammar\s*check|formal\s*hindi|polite\s*message)\b/i,
    ],
    weak: [
      /\b(write|letter|message|post|headline|tagline|summary|blog|article|wording|tone|hinglish|hindi\s*mein\s*likh\w*|likho)\b/i,
    ],
  },
  {
    id: "researcher",
    reason: "comparison, fact-check, or live research detected",
    strong: [
      /\b(compare|comparison|pros\s+and\s+cons|difference\s+between|side\s+by\s+side|fact[\s-]*check|verify|summarize\s+(?:this|the)\s+(?:link|url|page|article)|latest\s+news|current\s+rate|reviews?\s+of|alternatives?\s+to|vs\.?)\b/i,
      /https?:\/\/\S+/i,
    ],
    weak: [
      /\b(research|best|top\s+\d+|official\s*site|source|evidence|report|data|today|latest|news|update)\b/i,
    ],
  },
  {
    id: "wellness",
    reason: "health, fitness, sleep, or routine habit detected",
    strong: [
      /\b(workout|exercise|diet\s*plan|meal\s*plan|nutrition|calories?|protein|weight\s*loss|muscle|sleep\s*(?:cycle|schedule|hygiene)|insomnia|meditation|yoga|stress|burnout|hydration|doomscroll\w*|screen\s*time|morning\s*routine|habit\s*tracker)\b/i,
    ],
    weak: [
      /\b(health|fitness|sleep|food|breakfast|lunch|dinner|energy|tired|habit|routine|walk|running|gym|water|khana|neend)\b/i,
    ],
  },
  {
    id: "tutor",
    reason: "study, exam, quiz, or concept-learning request detected",
    strong: [
      /\b(ncert|diksha|swayam|nptel|bseb|bpsc|ssc|upsc|jee|neet|cuet|nta|syllabus|flashcard\w*|mnemonic\w*|active\s*recall|exam\s*prep|study\s*timetable|homework|chapter|theorem|derivation|pyq|mock\s*test|scholarship|ohm'?s\s*law|newton'?s|photosynthesis|constitution)\b/i,
      /^(?:learn|quiz|revise|doubt|teach)\s+/i,
    ],
    weak: [
      /\b(study|student|exam|class\s*\d+|physics|chemistry|biology|maths?|algebra|geometry|trigonometry|history|geography|polity|economics|quiz|revise|revision|marks|college|school|padhai|pariksha|samjhao)\b/i,
    ],
  },
];

export function suggestAgentForMessage(rawMessage: string): AgentRecommendation | null {
  const message = rawMessage.trim();
  if (message.length < 6 || message.startsWith("/")) return null;

  const mentioned = detectAgentMention(message);
  if (mentioned) return null;

  // Explicit multi-part / roadmap signals strongly suggest Multi-Agent Team
  const explicitTeam =
    /\b(multi[\s-]*agent|full\s*roadmap|end[\s-]*to[\s-]*end|complete\s*plan|90[\s-]*day\s*roadmap|step[\s-]*by[\s-]*step\s*launch|launch\s+plan|itinerary.*budget|budget.*itinerary)\b/i.test(
      message
    );

  const scored: Array<{
    id: Exclude<AgentId, "general" | "team">;
    score: number;
    reason: string;
  }> = [];

  for (const rule of AGENT_SIGNAL_RULES) {
    let score = 0;
    for (const rx of rule.strong) {
      if (rx.test(message)) score += 3;
    }
    for (const rx of rule.weak) {
      if (rx.test(message)) score += 1;
    }
    if (score > 0) {
      scored.push({ id: rule.id, score, reason: rule.reason });
    }
  }

  scored.sort((a, b) => b.score - a.score);

  const strongDomains = scored.filter((s) => s.score >= 3);
  if (explicitTeam || strongDomains.length >= 3) {
    const names = strongDomains
      .slice(0, 3)
      .map((s) => getAgentById(s.id).shortLabel)
      .join(", ");
    return {
      agentId: "team",
      confidence: "high",
      reason: names
        ? `combines multiple areas (${names})`
        : "multi-part goal suits coordinated specialists",
    };
  }

  const top = scored[0];
  if (!top || top.score < 2) return null;

  return {
    agentId: top.id,
    confidence: top.score >= 3 ? "high" : "medium",
    reason: top.reason,
  };
}
