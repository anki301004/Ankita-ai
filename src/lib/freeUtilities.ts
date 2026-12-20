export interface UnitConversionResult {
  value: number;
  from: string;
  to: string;
  result: number;
  formatted: string;
}

const LENGTH_TO_M: Record<string, number> = {
  mm: 0.001,
  cm: 0.01,
  m: 1,
  meter: 1,
  meters: 1,
  metre: 1,
  km: 1000,
  in: 0.0254,
  inch: 0.0254,
  inches: 0.0254,
  ft: 0.3048,
  foot: 0.3048,
  feet: 0.3048,
  yd: 0.9144,
  mi: 1609.344,
  mile: 1609.344,
  miles: 1609.344,
};

const WEIGHT_TO_G: Record<string, number> = {
  mg: 0.001,
  g: 1,
  gm: 1,
  gram: 1,
  grams: 1,
  kg: 1000,
  kgs: 1000,
  lb: 453.59237,
  lbs: 453.59237,
  oz: 28.3495231,
  quintal: 100000,
  ton: 1000000,
  tonne: 1000000,
};

const DATA_TO_BYTES: Record<string, number> = {
  b: 1,
  byte: 1,
  bytes: 1,
  kb: 1024,
  mb: 1024 ** 2,
  gb: 1024 ** 3,
  tb: 1024 ** 4,
};

const TIME_TO_SEC: Record<string, number> = {
  s: 1,
  sec: 1,
  secs: 1,
  second: 1,
  seconds: 1,
  min: 60,
  mins: 60,
  minute: 60,
  minutes: 60,
  h: 3600,
  hr: 3600,
  hrs: 3600,
  hour: 3600,
  hours: 3600,
  d: 86400,
  day: 86400,
  days: 86400,
  week: 604800,
  weeks: 604800,
};

function roundClean(num: number): number {
  return Math.round(num * 1000000) / 1000000;
}

export function convertUnitsOffline(
  value: number,
  rawFrom: string,
  rawTo: string
): UnitConversionResult | null {
  if (!Number.isFinite(value)) return null;
  const from = rawFrom.trim().toLowerCase();
  const to = rawTo.trim().toLowerCase();

  // Temperature
  const tempNorm = (u: string) => {
    if (u === "c" || u === "celsius" || u === "°c") return "c";
    if (u === "f" || u === "fahrenheit" || u === "°f") return "f";
    if (u === "k" || u === "kelvin") return "k";
    return null;
  };
  const tf = tempNorm(from);
  const tt = tempNorm(to);
  if (tf && tt) {
    let c = value;
    if (tf === "f") c = ((value - 32) * 5) / 9;
    if (tf === "k") c = value - 273.15;
    let out = c;
    if (tt === "f") out = (c * 9) / 5 + 32;
    if (tt === "k") out = c + 273.15;
    const rounded = roundClean(out);
    return {
      value,
      from: `°${tf.toUpperCase()}`.replace("°K", "K"),
      to: `°${tt.toUpperCase()}`.replace("°K", "K"),
      result: rounded,
      formatted: `${value} ${tf.toUpperCase()} = ${rounded} ${tt.toUpperCase()}`,
    };
  }

  const tables = [LENGTH_TO_M, WEIGHT_TO_G, DATA_TO_BYTES, TIME_TO_SEC];
  for (const table of tables) {
    if (Object.prototype.hasOwnProperty.call(table, from) && Object.prototype.hasOwnProperty.call(table, to)) {
      const result = roundClean((value * table[from]) / table[to]);
      return {
        value,
        from,
        to,
        result,
        formatted: `${value} ${from} = ${result} ${to}`,
      };
    }
  }

  return null;
}

export function calculateAgeOffline(dobIso: string): { years: number; months: number; days: number } | null {
  const match = dobIso.trim().match(/^(\d{4})-(\d{2})-(\d{2})$/);
  if (!match) return null;
  const birth = new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3]));
  if (
    birth.getFullYear() !== Number(match[1]) ||
    birth.getMonth() !== Number(match[2]) - 1 ||
    birth.getDate() !== Number(match[3])
  ) {
    return null;
  }
  const now = new Date();
  if (birth > now) return null;

  let years = now.getFullYear() - birth.getFullYear();
  let months = now.getMonth() - birth.getMonth();
  let days = now.getDate() - birth.getDate();

  if (days < 0) {
    months -= 1;
    const prevMonth = new Date(now.getFullYear(), now.getMonth(), 0);
    days += prevMonth.getDate();
  }
  if (months < 0) {
    years -= 1;
    months += 12;
  }
  return { years, months, days };
}

export function calculateBmiOffline(
  weightKg: number,
  heightCm: number
): { bmi: number; category: string } | null {
  if (!Number.isFinite(weightKg) || !Number.isFinite(heightCm) || weightKg <= 0 || heightCm <= 30) {
    return null;
  }
  const heightM = heightCm / 100;
  const bmi = Math.round((weightKg / (heightM * heightM)) * 10) / 10;
  let category = "Normal range";
  if (bmi < 18.5) category = "Underweight range";
  else if (bmi >= 25 && bmi < 30) category = "Overweight range";
  else if (bmi >= 30) category = "Obese range";
  return { bmi, category };
}

export const STUDY_TIPS: Array<{ title: string; tip: string }> = [
  {
    title: "Active Recall",
    tip: "Close your book after reading one page and write 3 bullet points from memory before checking back.",
  },
  {
    title: "Feynman Technique",
    tip: "Explain a hard concept out loud in simple Hinglish as if teaching a Class 8 friend. Any place you get stuck is the gap to revise.",
  },
  {
    title: "Spaced Repetition",
    tip: "Review new topics on Day 1, Day 3, Day 7, and Day 21 using your Revision flashcards instead of cramming once.",
  },
  {
    title: "Blurting Method",
    tip: "Set a 10-minute timer, write everything you know about a chapter on rough paper, then fill missing points in another color.",
  },
  {
    title: "Pomodoro 25/5",
    tip: "Study with full focus for 25 minutes (`timer 25`), then stand up, stretch, and drink water for 5 minutes without scrolling.",
  },
  {
    title: "SQ3R Reading",
    tip: "Survey headings, turn them into Questions, Read actively, Recite the main idea, and Review summary notes.",
  },
];

export const ANKITA_OFFLINE_PROMPT = `You are ANKITA, a multi-agent personal AI workspace that helps anyone across coding, business, writing, money planning, research, health habits, daily tasks, and study.
Answer first in 1-2 sentences, then explain in clear simple steps with practical examples.
Reply in the language the user writes in (English, Hindi, or simple Hinglish).
Prefer free zero-cost tools and resources. Never invent facts, links, or official dates.
For health, legal, or financial decisions, provide general information only and suggest consulting a qualified professional.`;
