import React, { useState } from "react";
import {
  BookmarkPlus,
  BookOpen,
  Calculator,
  Check,
  CloudSun,
  Copy,
  ExternalLink,
  Search,
  Sparkles,
} from "lucide-react";
import { apiFetch } from "../lib/api";
import {
  ANKITA_OFFLINE_PROMPT,
  calculateAgeOffline,
  convertUnitsOffline,
} from "../lib/freeUtilities";

interface FreeKitViewProps {
  defaultCity?: string;
  onSaveNote: (text: string) => void;
  onNotify: (msg: string) => void;
}

interface WikiResult {
  title: string;
  description?: string;
  extract: string;
  lang: "en" | "hi";
  url: string;
}

interface DictResult {
  word: string;
  phonetic?: string;
  meanings: Array<{
    partOfSpeech: string;
    definitions: Array<{ definition: string; example?: string }>;
    synonyms: string[];
  }>;
  sourceUrl: string;
}

interface WeatherResult {
  location: string;
  temperatureC: number | null;
  feelsLikeC: number | null;
  humidity: number | null;
  windKmh: number | null;
  condition: string;
  maxC: number | null;
  minC: number | null;
  rainChance: number | null;
  sourceUrl: string;
}

const UNIT_OPTIONS = [
  "km",
  "m",
  "cm",
  "mm",
  "mi",
  "ft",
  "in",
  "kg",
  "g",
  "lb",
  "oz",
  "c",
  "f",
  "k",
  "gb",
  "mb",
  "kb",
  "hr",
  "min",
  "sec",
  "day",
];

export function FreeKitView({ defaultCity = "Gaya", onSaveNote, onNotify }: FreeKitViewProps) {
  // Wikipedia
  const [wikiQuery, setWikiQuery] = useState("");
  const [wikiLang, setWikiLang] = useState<"en" | "hi">("en");
  const [wikiLoading, setWikiLoading] = useState(false);
  const [wikiResult, setWikiResult] = useState<WikiResult | null>(null);
  const [wikiError, setWikiError] = useState<string | null>(null);

  // Dictionary
  const [dictWord, setDictWord] = useState("");
  const [dictLoading, setDictLoading] = useState(false);
  const [dictResult, setDictResult] = useState<DictResult | null>(null);
  const [dictError, setDictError] = useState<string | null>(null);

  // Weather
  const [cityInput, setCityInput] = useState(defaultCity || "Gaya");
  const [weatherLoading, setWeatherLoading] = useState(false);
  const [weatherResult, setWeatherResult] = useState<WeatherResult | null>(null);
  const [weatherError, setWeatherError] = useState<string | null>(null);

  // Offline Unit Converter
  const [unitVal, setUnitVal] = useState("1");
  const [unitFrom, setUnitFrom] = useState("km");
  const [unitTo, setUnitTo] = useState("m");

  // Exam Marks %
  const [marksGot, setMarksGot] = useState("");
  const [marksTotal, setMarksTotal] = useState("500");

  // Age Calculator
  const [dobInput, setDobInput] = useState("");

  // Offline prompt copy
  const [copiedPrompt, setCopiedPrompt] = useState(false);

  const unitConversion = convertUnitsOffline(Number(unitVal), unitFrom, unitTo);

  const marksPct = (() => {
    const got = Number(marksGot);
    const total = Number(marksTotal);
    if (!marksGot.trim() || !Number.isFinite(got) || !Number.isFinite(total) || total <= 0) {
      return null;
    }
    const pct = Math.round((got / total) * 10000) / 100;
    const division =
      pct >= 75
        ? "Distinction"
        : pct >= 60
        ? "First Division"
        : pct >= 45
        ? "Second Division"
        : pct >= 33
        ? "Pass"
        : "Needs improvement";
    return { pct, division };
  })();

  const ageResult = dobInput ? calculateAgeOffline(dobInput) : null;

  const handleWikiSearch = async (e: React.FormEvent) => {
    e.preventDefault();
    const q = wikiQuery.trim();
    if (!q) return;
    setWikiLoading(true);
    setWikiError(null);
    try {
      const res = await apiFetch(
        `/api/free/wiki?q=${encodeURIComponent(q)}&lang=${wikiLang}`
      );
      const data = await res.json();
      if (!res.ok) {
        setWikiResult(null);
        setWikiError(data.error || "Could not load summary.");
      } else {
        setWikiResult(data as WikiResult);
      }
    } catch {
      setWikiResult(null);
      setWikiError("Network error while reaching Wikipedia.");
    } finally {
      setWikiLoading(false);
    }
  };

  const handleDictSearch = async (e: React.FormEvent) => {
    e.preventDefault();
    const word = dictWord.trim();
    if (!word) return;
    setDictLoading(true);
    setDictError(null);
    try {
      const res = await apiFetch(`/api/free/define?word=${encodeURIComponent(word)}`);
      const data = await res.json();
      if (!res.ok) {
        setDictResult(null);
        setDictError(data.error || "Word not found.");
      } else {
        setDictResult(data as DictResult);
      }
    } catch {
      setDictResult(null);
      setDictError("Network error while reaching dictionary.");
    } finally {
      setDictLoading(false);
    }
  };

  const handleWeatherSearch = async (e: React.FormEvent) => {
    e.preventDefault();
    const city = cityInput.trim() || "Gaya";
    setWeatherLoading(true);
    setWeatherError(null);
    try {
      const res = await apiFetch(`/api/free/weather?city=${encodeURIComponent(city)}`);
      const data = await res.json();
      if (!res.ok) {
        setWeatherResult(null);
        setWeatherError(data.error || "Could not load weather.");
      } else {
        setWeatherResult(data as WeatherResult);
      }
    } catch {
      setWeatherResult(null);
      setWeatherError("Network error while loading weather.");
    } finally {
      setWeatherLoading(false);
    }
  };

  const handleCopyPrompt = async () => {
    try {
      await navigator.clipboard.writeText(ANKITA_OFFLINE_PROMPT);
      setCopiedPrompt(true);
      onNotify("Copied Ankita prompt for Ollama / LM Studio.");
      window.setTimeout(() => setCopiedPrompt(false), 1800);
    } catch {
      onNotify("Could not copy automatically. Select the text below.");
    }
  };

  return (
    <div className="space-y-6">
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        {/* Free Wikipedia Reader */}
        <section className="space-y-3 rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#151B23]">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2">
              <BookOpen className="h-4 w-4 text-[#0F5C6E] dark:text-[#38A3B8]" />
              <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#E8EEF5]">
                Wikipedia Quick Reader
              </h2>
            </div>
            <div className="inline-flex rounded-lg border border-[#DDE2E8] p-0.5 dark:border-[#283140]">
              <button
                type="button"
                onClick={() => setWikiLang("en")}
                className={`rounded-md px-2 py-1 text-[11px] font-medium ${
                  wikiLang === "en"
                    ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                    : "text-[#525C6E] dark:text-[#93A0B4]"
                }`}
              >
                EN
              </button>
              <button
                type="button"
                onClick={() => setWikiLang("hi")}
                className={`rounded-md px-2 py-1 text-[11px] font-medium ${
                  wikiLang === "hi"
                    ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                    : "text-[#525C6E] dark:text-[#93A0B4]"
                }`}
              >
                हिंदी
              </button>
            </div>
          </div>

          <form onSubmit={(e) => void handleWikiSearch(e)} className="flex gap-2">
            <input
              type="text"
              value={wikiQuery}
              onChange={(e) => setWikiQuery(e.target.value)}
              placeholder={wikiLang === "hi" ? "विषय लिखें (जैसे: नालंदा)" : "Topic (e.g., Nalanda University)"}
              className="min-h-[42px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
            />
            <button
              type="submit"
              disabled={wikiLoading}
              className="inline-flex min-h-[42px] shrink-0 items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-3.5 text-xs font-medium text-white hover:bg-[#0B4654] disabled:opacity-60 dark:bg-[#38A3B8] dark:text-[#0B1117]"
            >
              <Search className="h-3.5 w-3.5" />
              <span>{wikiLoading ? "..." : "Read"}</span>
            </button>
          </form>

          {wikiError && <p className="text-xs text-amber-700 dark:text-amber-400">{wikiError}</p>}

          {wikiResult && (
            <div className="space-y-2 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 text-xs dark:border-[#283140] dark:bg-[#0D1117]">
              <p className="text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
                {wikiResult.title}
              </p>
              {wikiResult.description && (
                <p className="text-[11px] text-[#525C6E] dark:text-[#93A0B4]">
                  {wikiResult.description}
                </p>
              )}
              <p className="leading-relaxed text-[#141923] dark:text-[#D5DCE6]">
                {wikiResult.extract}
              </p>
              <div className="flex flex-wrap items-center gap-2 pt-1">
                <a
                  href={wikiResult.url}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="inline-flex items-center gap-1 font-medium text-[#0F5C6E] hover:underline dark:text-[#38A3B8]"
                >
                  <span>Full article</span>
                  <ExternalLink className="h-3 w-3" />
                </a>
                <button
                  type="button"
                  onClick={() =>
                    onSaveNote(`${wikiResult.title}: ${wikiResult.extract.slice(0, 220)}...`)
                  }
                  className="inline-flex items-center gap-1 font-medium text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
                >
                  <BookmarkPlus className="h-3.5 w-3.5" />
                  <span>Save note</span>
                </button>
              </div>
            </div>
          )}
        </section>

        {/* Free English Dictionary */}
        <section className="space-y-3 rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#151B23]">
          <div className="flex items-center gap-2">
            <Sparkles className="h-4 w-4 text-[#0F5C6E] dark:text-[#38A3B8]" />
            <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#E8EEF5]">
              Free English Dictionary
            </h2>
          </div>

          <form onSubmit={(e) => void handleDictSearch(e)} className="flex gap-2">
            <input
              type="text"
              value={dictWord}
              onChange={(e) => setDictWord(e.target.value)}
              placeholder="Word (e.g., resilient, gravity)"
              className="min-h-[42px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
            />
            <button
              type="submit"
              disabled={dictLoading}
              className="inline-flex min-h-[42px] shrink-0 items-center gap-1.5 rounded-xl bg-[#0F5C6E] px-3.5 text-xs font-medium text-white hover:bg-[#0B4654] disabled:opacity-60 dark:bg-[#38A3B8] dark:text-[#0B1117]"
            >
              <Search className="h-3.5 w-3.5" />
              <span>{dictLoading ? "..." : "Define"}</span>
            </button>
          </form>

          {dictError && <p className="text-xs text-amber-700 dark:text-amber-400">{dictError}</p>}

          {dictResult && (
            <div className="space-y-2 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 text-xs dark:border-[#283140] dark:bg-[#0D1117]">
              <div className="flex items-baseline gap-2">
                <p className="text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
                  {dictResult.word}
                </p>
                {dictResult.phonetic && (
                  <span className="font-mono text-[11px] text-[#525C6E] dark:text-[#93A0B4]">
                    {dictResult.phonetic}
                  </span>
                )}
              </div>
              {dictResult.meanings.slice(0, 2).map((m, idx) => (
                <div key={`${m.partOfSpeech}-${idx}`} className="space-y-1">
                  <p className="font-semibold italic text-[#0F5C6E] dark:text-[#38A3B8]">
                    {m.partOfSpeech}
                  </p>
                  {m.definitions.map((d, di) => (
                    <div key={di} className="space-y-0.5">
                      <p className="text-[#141923] dark:text-[#D5DCE6]">• {d.definition}</p>
                      {d.example && (
                        <p className="pl-3 text-[11px] italic text-[#525C6E] dark:text-[#93A0B4]">
                          &ldquo;{d.example}&rdquo;
                        </p>
                      )}
                    </div>
                  ))}
                  {m.synonyms.length > 0 && (
                    <p className="text-[11px] text-[#525C6E] dark:text-[#93A0B4]">
                      Synonyms: {m.synonyms.join(", ")}
                    </p>
                  )}
                </div>
              ))}
              <div className="flex flex-wrap items-center gap-3 pt-1">
                <a
                  href={dictResult.sourceUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="inline-flex items-center gap-1 font-medium text-[#0F5C6E] hover:underline dark:text-[#38A3B8]"
                >
                  <span>Wiktionary</span>
                  <ExternalLink className="h-3 w-3" />
                </a>
                <button
                  type="button"
                  onClick={() => {
                    const firstDef =
                      dictResult.meanings[0]?.definitions[0]?.definition || "";
                    if (firstDef) onSaveNote(`${dictResult.word}: ${firstDef}`);
                  }}
                  className="inline-flex items-center gap-1 font-medium text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
                >
                  <BookmarkPlus className="h-3.5 w-3.5" />
                  <span>Save note</span>
                </button>
              </div>
            </div>
          )}
        </section>
      </div>

      {/* Live Weather (Open-Meteo, no key needed) */}
      <section className="space-y-3 rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#151B23]">
        <div className="flex items-center gap-2">
          <CloudSun className="h-4 w-4 text-[#0F5C6E] dark:text-[#38A3B8]" />
          <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#E8EEF5]">
            Live Weather (Free · Open-Meteo)
          </h2>
        </div>

        <form onSubmit={(e) => void handleWeatherSearch(e)} className="flex gap-2">
          <input
            type="text"
            value={cityInput}
            onChange={(e) => setCityInput(e.target.value)}
            placeholder="City (e.g., Gaya, Patna, Delhi)"
            className="min-h-[42px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
          />
          <button
            type="submit"
            disabled={weatherLoading}
            className="min-h-[42px] shrink-0 rounded-xl bg-[#0F5C6E] px-4 text-xs font-medium text-white hover:bg-[#0B4654] disabled:opacity-60 dark:bg-[#38A3B8] dark:text-[#0B1117]"
          >
            {weatherLoading ? "Checking..." : "Check"}
          </button>
        </form>

        {weatherError && (
          <p className="text-xs text-amber-700 dark:text-amber-400">{weatherError}</p>
        )}

        {weatherResult && (
          <div className="grid grid-cols-2 gap-3 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3.5 text-xs sm:grid-cols-4 dark:border-[#283140] dark:bg-[#0D1117]">
            <div className="col-span-2 sm:col-span-4 flex flex-wrap items-baseline justify-between gap-2">
              <p className="text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
                {weatherResult.location}
              </p>
              <p className="font-medium text-[#0F5C6E] dark:text-[#38A3B8]">
                {weatherResult.condition}
              </p>
            </div>
            <div>
              <p className="text-[#525C6E] dark:text-[#93A0B4]">Temperature</p>
              <p className="mt-0.5 font-mono text-base font-semibold tabular-nums text-[#141923] dark:text-[#E8EEF5]">
                {weatherResult.temperatureC ?? "—"}°C
              </p>
            </div>
            <div>
              <p className="text-[#525C6E] dark:text-[#93A0B4]">High / Low</p>
              <p className="mt-0.5 font-mono text-sm font-semibold tabular-nums text-[#141923] dark:text-[#E8EEF5]">
                {weatherResult.maxC ?? "—"}° / {weatherResult.minC ?? "—"}°
              </p>
            </div>
            <div>
              <p className="text-[#525C6E] dark:text-[#93A0B4]">Humidity</p>
              <p className="mt-0.5 font-mono text-sm font-semibold tabular-nums text-[#141923] dark:text-[#E8EEF5]">
                {weatherResult.humidity ?? "—"}%
              </p>
            </div>
            <div>
              <p className="text-[#525C6E] dark:text-[#93A0B4]">Rain / Wind</p>
              <p className="mt-0.5 font-mono text-sm font-semibold tabular-nums text-[#141923] dark:text-[#E8EEF5]">
                {weatherResult.rainChance ?? "—"}% · {weatherResult.windKmh ?? "—"} km/h
              </p>
            </div>
          </div>
        )}
      </section>

      {/* 100% Offline Calculators */}
      <section className="space-y-4 rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#151B23]">
        <div className="flex items-center gap-2">
          <Calculator className="h-4 w-4 text-[#0F5C6E] dark:text-[#38A3B8]" />
          <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#E8EEF5]">
            Offline Student Calculators
          </h2>
        </div>

        <div className="grid grid-cols-1 gap-4 md:grid-cols-3">
          {/* Unit Converter */}
          <div className="space-y-2 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 dark:border-[#283140] dark:bg-[#0D1117]">
            <p className="text-xs font-semibold text-[#141923] dark:text-[#E8EEF5]">
              Unit Converter
            </p>
            <input
              type="number"
              value={unitVal}
              onChange={(e) => setUnitVal(e.target.value)}
              className="min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-white px-2.5 font-mono text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
            />
            <div className="flex items-center gap-1.5">
              <select
                value={unitFrom}
                onChange={(e) => setUnitFrom(e.target.value)}
                className="min-h-[36px] flex-1 rounded-lg border border-[#DDE2E8] bg-white px-2 text-xs text-[#141923] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
              >
                {UNIT_OPTIONS.map((u) => (
                  <option key={u} value={u}>
                    {u}
                  </option>
                ))}
              </select>
              <span className="text-xs text-[#525C6E]">→</span>
              <select
                value={unitTo}
                onChange={(e) => setUnitTo(e.target.value)}
                className="min-h-[36px] flex-1 rounded-lg border border-[#DDE2E8] bg-white px-2 text-xs text-[#141923] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
              >
                {UNIT_OPTIONS.map((u) => (
                  <option key={u} value={u}>
                    {u}
                  </option>
                ))}
              </select>
            </div>
            <p className="font-mono text-xs font-semibold tabular-nums text-[#0F5C6E] dark:text-[#38A3B8]">
              {unitConversion ? unitConversion.formatted : "Pick matching units"}
            </p>
          </div>

          {/* Exam Percentage */}
          <div className="space-y-2 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 dark:border-[#283140] dark:bg-[#0D1117]">
            <p className="text-xs font-semibold text-[#141923] dark:text-[#E8EEF5]">
              Exam Marks %
            </p>
            <div className="flex items-center gap-1.5">
              <input
                type="number"
                value={marksGot}
                onChange={(e) => setMarksGot(e.target.value)}
                placeholder="Obtained"
                className="min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-white px-2.5 font-mono text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
              />
              <span className="text-xs text-[#525C6E]">/</span>
              <input
                type="number"
                value={marksTotal}
                onChange={(e) => setMarksTotal(e.target.value)}
                placeholder="Total"
                className="min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-white px-2.5 font-mono text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
              />
            </div>
            <p className="font-mono text-xs font-semibold tabular-nums text-[#0F5C6E] dark:text-[#38A3B8]">
              {marksPct ? `${marksPct.pct}% · ${marksPct.division}` : "Enter marks above"}
            </p>
          </div>

          {/* Exact Age */}
          <div className="space-y-2 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 dark:border-[#283140] dark:bg-[#0D1117]">
            <p className="text-xs font-semibold text-[#141923] dark:text-[#E8EEF5]">
              Exact Age Calculator
            </p>
            <input
              type="date"
              value={dobInput}
              onChange={(e) => setDobInput(e.target.value)}
              className="min-h-[38px] w-full rounded-lg border border-[#DDE2E8] bg-white px-2.5 font-mono text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5]"
            />
            <p className="font-mono text-xs font-semibold tabular-nums text-[#0F5C6E] dark:text-[#38A3B8]">
              {ageResult
                ? `${ageResult.years}y ${ageResult.months}m ${ageResult.days}d`
                : "Select date of birth"}
            </p>
          </div>
        </div>
      </section>

      {/* Free Forever Offline AI Blueprint */}
      <section className="space-y-3 rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#151B23]">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#E8EEF5]">
              Run ANKITA Locally (Unlimited Offline AI)
            </h2>
            <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#93A0B4]">
              Copy this exact prompt into free open-source desktop apps like Ollama or LM Studio to chat offline with zero API limits.
            </p>
          </div>
          <button
            type="button"
            onClick={() => void handleCopyPrompt()}
            className="inline-flex min-h-[38px] shrink-0 items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
          >
            {copiedPrompt ? (
              <Check className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" />
            ) : (
              <Copy className="h-3.5 w-3.5" />
            )}
            <span>{copiedPrompt ? "Copied" : "Copy Prompt"}</span>
          </button>
        </div>
        <pre className="whitespace-pre-wrap rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 font-mono text-[11px] leading-relaxed text-[#525C6E] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#93A0B4]">
          {ANKITA_OFFLINE_PROMPT}
        </pre>
        <p className="text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
          Cloud failover is also ready on the server: add optional free keys (<code className="font-mono">GROQ_API_KEY</code> or <code className="font-mono">OPENROUTER_API_KEY</code>) in <strong>Settings &gt; Secrets</strong> so ANKITA automatically switches providers whenever one hits a free-tier limit.
        </p>
      </section>
    </div>
  );
}
