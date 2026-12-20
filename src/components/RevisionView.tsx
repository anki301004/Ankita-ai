import React, { useMemo, useState } from "react";
import { Plus, RotateCcw, Trash2 } from "lucide-react";
import type { Flashcard, WeakTopic } from "../types";

interface RevisionViewProps {
  flashcards: Flashcard[];
  weakTopics: WeakTopic[];
  onReviewCard: (id: string, rating: "again" | "good" | "easy") => void;
  onAddCard: (front: string, back: string, subject: string) => void;
  onDeleteCard: (id: string) => void;
  onAddWeakTopic: (topic: string, subject: string) => void;
  onCycleWeakStatus: (id: string) => void;
  onDeleteWeakTopic: (id: string) => void;
  onAskAnkitaToRevise: (topic: string) => void;
}

export function RevisionView({
  flashcards,
  weakTopics,
  onReviewCard,
  onAddCard,
  onDeleteCard,
  onAddWeakTopic,
  onCycleWeakStatus,
  onDeleteWeakTopic,
  onAskAnkitaToRevise,
}: RevisionViewProps) {
  const [section, setSection] = useState<"flashcards" | "weak">("flashcards");
  const [showAnswer, setShowAnswer] = useState(false);

  // Add card form
  const [cardFront, setCardFront] = useState("");
  const [cardBack, setCardBack] = useState("");
  const [cardSubject, setCardSubject] = useState("");
  const [showCardForm, setShowCardForm] = useState(false);

  // Add weak topic form
  const [weakInput, setWeakInput] = useState("");
  const [weakSubject, setWeakSubject] = useState("");

  const now = Date.now();
  const dueCards = useMemo(
    () => flashcards.filter((c) => c.nextReviewAt <= now),
    [flashcards, now]
  );
  const currentCard = dueCards[0] ?? null;

  const activeWeakCount = weakTopics.filter((w) => w.status !== "mastered").length;

  const handleCardSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!cardFront.trim() || !cardBack.trim()) return;
    onAddCard(cardFront.trim(), cardBack.trim(), cardSubject.trim() || "General");
    setCardFront("");
    setCardBack("");
    setCardSubject("");
    setShowCardForm(false);
  };

  const handleWeakSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!weakInput.trim()) return;
    onAddWeakTopic(weakInput.trim(), weakSubject.trim() || "General");
    setWeakInput("");
    setWeakSubject("");
  };

  return (
    <div className="h-full overflow-y-auto bg-[#F6F7F9] px-4 py-6 subtle-scroll dark:bg-[#0D1117] sm:px-6">
      <div className="mx-auto max-w-4xl space-y-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
          <div>
            <h1 className="font-display text-2xl font-semibold tracking-tight text-[#141923] dark:text-[#E8EEF5]">
              Active Recall & Revision
            </h1>
            <p className="mt-1 text-sm text-[#525C6E] dark:text-[#93A0B4]">
              <span className="tabular-nums">{dueCards.length}</span> flashcards due
              <span aria-hidden="true"> · </span>
              <span className="tabular-nums">{flashcards.length}</span> total cards
              <span aria-hidden="true"> · </span>
              <span className="tabular-nums">{activeWeakCount}</span> weak topics to revise
            </p>
          </div>

          <div className="inline-flex rounded-xl border border-[#DDE2E8] bg-white p-1 dark:border-[#283140] dark:bg-[#151B23]">
            <button
              type="button"
              onClick={() => setSection("flashcards")}
              className={`min-h-[38px] whitespace-nowrap rounded-lg px-4 py-1.5 text-sm font-medium transition-colors ${
                section === "flashcards"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              Flashcards
            </button>
            <button
              type="button"
              onClick={() => setSection("weak")}
              className={`min-h-[38px] whitespace-nowrap rounded-lg px-4 py-1.5 text-sm font-medium transition-colors ${
                section === "weak"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:text-[#E8EEF5]"
              }`}
            >
              Weak Topics
            </button>
          </div>
        </div>

        {section === "flashcards" ? (
          <div className="space-y-6">
            {/* Active Review Stage */}
            {currentCard ? (
              <div className="rounded-2xl border border-[#DDE2E8] bg-white p-6 dark:border-[#283140] dark:bg-[#151B23]">
                <div className="mb-4 flex items-center justify-between text-xs text-[#525C6E] dark:text-[#93A0B4]">
                  <span>
                    {currentCard.subject}
                    <span aria-hidden="true"> · </span>
                    Reviewed <span className="tabular-nums">{currentCard.reviewCount}</span> times
                  </span>
                  <span className="tabular-nums">
                    {dueCards.length} left today
                  </span>
                </div>

                <div className="min-h-[140px] py-4">
                  <p className="text-xs font-medium text-[#525C6E] dark:text-[#93A0B4]">
                    Question
                  </p>
                  <p className="mt-2 font-display text-xl font-semibold leading-snug text-[#141923] dark:text-[#E8EEF5]">
                    {currentCard.front}
                  </p>

                  {showAnswer && (
                    <div className="mt-5 border-t border-[#DDE2E8] pt-4 dark:border-[#283140]">
                      <p className="text-xs font-medium text-[#0F5C6E] dark:text-[#38A3B8]">
                        Answer
                      </p>
                      <p className="mt-1.5 text-[15px] leading-relaxed text-[#141923] dark:text-[#E8EEF5]">
                        {currentCard.back}
                      </p>
                    </div>
                  )}
                </div>

                <div className="mt-4 flex flex-wrap items-center gap-2.5">
                  {!showAnswer ? (
                    <button
                      type="button"
                      onClick={() => setShowAnswer(true)}
                      className="min-h-[44px] w-full rounded-xl bg-[#0F5C6E] px-5 py-2.5 text-sm font-medium text-white hover:bg-[#0B4654] sm:w-auto dark:bg-[#38A3B8] dark:text-[#0B1117]"
                    >
                      Show Answer
                    </button>
                  ) : (
                    <>
                      <button
                        type="button"
                        onClick={() => {
                          onReviewCard(currentCard.id, "again");
                          setShowAnswer(false);
                        }}
                        className="min-h-[44px] flex-1 rounded-xl border border-amber-300 bg-amber-50 px-4 py-2 text-sm font-medium text-amber-800 hover:bg-amber-100 dark:border-amber-800 dark:bg-amber-950/40 dark:text-amber-300"
                      >
                        Again (10m)
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          onReviewCard(currentCard.id, "good");
                          setShowAnswer(false);
                        }}
                        className="min-h-[44px] flex-1 rounded-xl bg-[#0F5C6E] px-4 py-2 text-sm font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                      >
                        Good
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          onReviewCard(currentCard.id, "easy");
                          setShowAnswer(false);
                        }}
                        className="min-h-[44px] flex-1 rounded-xl border border-emerald-300 bg-emerald-50 px-4 py-2 text-sm font-medium text-emerald-800 hover:bg-emerald-100 dark:border-emerald-800 dark:bg-emerald-950/40 dark:text-emerald-300"
                      >
                        Easy
                      </button>
                    </>
                  )}
                </div>
              </div>
            ) : (
              <div className="rounded-2xl border border-[#DDE2E8] bg-white p-6 dark:border-[#283140] dark:bg-[#151B23]">
                <h2 className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]">
                  {flashcards.length === 0
                    ? "No flashcards yet"
                    : "All caught up for today"}
                </h2>
                <p className="mt-1.5 text-sm text-[#525C6E] dark:text-[#93A0B4]">
                  {flashcards.length === 0
                    ? "Click 'Make flashcards' under any Ankita answer in Chat, or add your own card below."
                    : "Great active recall work. Come back later when your spaced-repetition intervals are due."}
                </p>
              </div>
            )}

            {/* Add Card Toggle & Form */}
            <div className="flex items-center justify-between">
              <h2 className="font-display text-base font-semibold text-[#141923] dark:text-[#E8EEF5]">
                Your Deck (<span className="tabular-nums">{flashcards.length}</span>)
              </h2>
              <button
                type="button"
                onClick={() => setShowCardForm((v) => !v)}
                className="inline-flex min-h-[40px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] bg-white px-3.5 py-2 text-sm font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:bg-[#151B23] dark:text-[#E8EEF5] dark:hover:bg-[#1D2530]"
              >
                <Plus className="h-4 w-4" />
                <span>Add Card</span>
              </button>
            </div>

            {showCardForm && (
              <form
                onSubmit={handleCardSubmit}
                className="space-y-3 rounded-2xl border border-[#DDE2E8] bg-white p-4 dark:border-[#283140] dark:bg-[#151B23]"
              >
                <input
                  type="text"
                  required
                  value={cardSubject}
                  onChange={(e) => setCardSubject(e.target.value)}
                  placeholder="Subject (e.g., Physics, Polity)"
                  className="min-h-[44px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                />
                <input
                  type="text"
                  required
                  value={cardFront}
                  onChange={(e) => setCardFront(e.target.value)}
                  placeholder="Question (front)"
                  className="min-h-[44px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                />
                <textarea
                  rows={2}
                  required
                  value={cardBack}
                  onChange={(e) => setCardBack(e.target.value)}
                  placeholder="Short answer (back)"
                  className="w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 py-2.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
                />
                <div className="flex justify-end gap-2">
                  <button
                    type="button"
                    onClick={() => setShowCardForm(false)}
                    className="min-h-[40px] rounded-xl px-4 text-sm font-medium text-[#525C6E] dark:text-[#93A0B4]"
                  >
                    Cancel
                  </button>
                  <button
                    type="submit"
                    className="min-h-[40px] rounded-xl bg-[#0F5C6E] px-4 text-sm font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
                  >
                    Save Card
                  </button>
                </div>
              </form>
            )}

            {flashcards.length > 0 && (
              <div className="divide-y divide-[#DDE2E8] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white dark:divide-[#283140] dark:border-[#283140] dark:bg-[#151B23]">
                {flashcards.map((card) => {
                  const isDue = card.nextReviewAt <= now;
                  return (
                    <div
                      key={card.id}
                      className="flex items-start justify-between gap-4 p-4"
                    >
                      <div className="min-w-0 flex-1">
                        <p className="text-xs text-[#525C6E] dark:text-[#93A0B4]">
                          {card.subject}
                          <span aria-hidden="true"> · </span>
                          {isDue
                            ? "Due now"
                            : `Next in ${card.intervalDays}d`}
                        </p>
                        <p className="mt-1 text-sm font-medium text-[#141923] dark:text-[#E8EEF5]">
                          {card.front}
                        </p>
                        <p className="mt-0.5 text-sm text-[#525C6E] dark:text-[#93A0B4]">
                          {card.back}
                        </p>
                      </div>
                      <button
                        type="button"
                        onClick={() => onDeleteCard(card.id)}
                        aria-label="Delete flashcard"
                        className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl text-[#525C6E] hover:bg-[#EDF0F4] hover:text-red-600 dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
                      >
                        <Trash2 className="h-4 w-4" />
                      </button>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        ) : (
          <div className="space-y-5">
            <form
              onSubmit={handleWeakSubmit}
              className="flex flex-col gap-2.5 rounded-2xl border border-[#DDE2E8] bg-white p-4 sm:flex-row dark:border-[#283140] dark:bg-[#151B23]"
            >
              <input
                type="text"
                required
                value={weakInput}
                onChange={(e) => setWeakInput(e.target.value)}
                placeholder="Weak topic (e.g., Integration by parts)"
                className="min-h-[44px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
              <input
                type="text"
                value={weakSubject}
                onChange={(e) => setWeakSubject(e.target.value)}
                placeholder="Subject (optional)"
                className="min-h-[44px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none sm:w-44 dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
              <button
                type="submit"
                className="min-h-[44px] whitespace-nowrap rounded-xl bg-[#0F5C6E] px-5 text-sm font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
              >
                Add Topic
              </button>
            </form>

            {weakTopics.length === 0 ? (
              <div className="rounded-2xl border border-[#DDE2E8] bg-white p-6 dark:border-[#283140] dark:bg-[#151B23]">
                <p className="text-sm text-[#525C6E] dark:text-[#93A0B4]">
                  No weak topics tracked yet. Add one above or type{" "}
                  <code className="font-mono text-[#0F5C6E] dark:text-[#38A3B8]">
                    weak Thermodynamics
                  </code>{" "}
                  in Chat so Ankita brings it back for revision.
                </p>
              </div>
            ) : (
              <div className="divide-y divide-[#DDE2E8] overflow-hidden rounded-2xl border border-[#DDE2E8] bg-white dark:divide-[#283140] dark:border-[#283140] dark:bg-[#151B23]">
                {weakTopics.map((item) => {
                  const statusLabel =
                    item.status === "mastered"
                      ? "Mastered"
                      : item.status === "improving"
                      ? "Improving"
                      : "Needs Review";
                  const statusClass =
                    item.status === "mastered"
                      ? "text-emerald-700 dark:text-emerald-400"
                      : item.status === "improving"
                      ? "text-[#0F5C6E] dark:text-[#38A3B8]"
                      : "text-amber-700 dark:text-amber-400";

                  return (
                    <div
                      key={item.id}
                      className="flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between"
                    >
                      <div className="min-w-0">
                        <p className="text-sm font-semibold text-[#141923] dark:text-[#E8EEF5]">
                          {item.topic}
                        </p>
                        <p className="mt-0.5 text-xs text-[#525C6E] dark:text-[#93A0B4]">
                          {item.subject}
                          <span aria-hidden="true"> · </span>
                          <span className={`font-medium ${statusClass}`}>
                            {statusLabel}
                          </span>
                          <span aria-hidden="true"> · </span>
                          Revised <span className="tabular-nums">{item.reviewCount}</span>×
                        </p>
                      </div>

                      <div className="flex flex-wrap items-center gap-2">
                        <button
                          type="button"
                          onClick={() => onAskAnkitaToRevise(item.topic)}
                          className="inline-flex min-h-[38px] items-center gap-1.5 rounded-lg bg-[#E6F2F4] px-3 text-xs font-medium text-[#0F5C6E] hover:bg-[#D5E9ED] dark:bg-[#132C34] dark:text-[#38A3B8]"
                        >
                          <RotateCcw className="h-3.5 w-3.5" />
                          <span>Revise with Ankita</span>
                        </button>
                        <button
                          type="button"
                          onClick={() => onCycleWeakStatus(item.id)}
                          className="min-h-[38px] rounded-lg border border-[#DDE2E8] px-3 text-xs font-medium text-[#141923] hover:bg-[#EDF0F4] dark:border-[#283140] dark:text-[#E8EEF5] dark:hover:bg-[#1D2530]"
                        >
                          Update Status
                        </button>
                        <button
                          type="button"
                          onClick={() => onDeleteWeakTopic(item.id)}
                          aria-label="Delete weak topic"
                          className="flex h-[38px] w-[38px] items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] hover:text-red-600 dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
                        >
                          <Trash2 className="h-4 w-4" />
                        </button>
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        )}
      </div>
    </div>
  );
}
