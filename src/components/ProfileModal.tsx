import React, { useState } from "react";
import { X } from "lucide-react";
import type { StudentProfile } from "../types";

interface ProfileModalProps {
  profile: StudentProfile;
  onSave: (profile: StudentProfile) => void;
  onClose: () => void;
}

export function ProfileModal({ profile, onSave, onClose }: ProfileModalProps) {
  const [draft, setDraft] = useState<StudentProfile>(profile);

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    onSave(draft);
    onClose();
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-end justify-center bg-black/50 p-0 sm:items-center sm:p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby="profile-modal-title"
      onClick={onClose}
    >
      <div
        className="w-full max-w-lg overflow-hidden rounded-t-3xl border border-[#DDE2E8] bg-white shadow-xl sm:rounded-2xl dark:border-[#283140] dark:bg-[#151B23]"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="flex items-center justify-between border-b border-[#DDE2E8] px-5 py-4 dark:border-[#283140]">
          <h2
            id="profile-modal-title"
            className="font-display text-lg font-semibold text-[#141923] dark:text-[#E8EEF5]"
          >
            Your Profile
          </h2>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close profile dialog"
            className="flex h-10 w-10 items-center justify-center rounded-xl text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
          >
            <X className="h-5 w-5" />
          </button>
        </div>

        <form onSubmit={handleSubmit} className="max-h-[78vh] space-y-4 overflow-y-auto p-5 subtle-scroll">
          <p className="text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
            Saved only on your device to personalize all Ankita specialist agents. Do not enter passwords, Aadhaar, bank details, or private IDs.
          </p>

          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
            <div>
              <label className="mb-1 block text-xs font-medium text-[#141923] dark:text-[#E8EEF5]">
                Your name
              </label>
              <input
                type="text"
                value={draft.name}
                onChange={(e) => setDraft({ ...draft, name: e.target.value })}
                placeholder="e.g., Ankit"
                className="min-h-[44px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
            </div>

            <div>
              <label className="mb-1 block text-xs font-medium text-[#141923] dark:text-[#E8EEF5]">
                City / State
              </label>
              <input
                type="text"
                value={draft.city}
                onChange={(e) => setDraft({ ...draft, city: e.target.value })}
                placeholder="Gaya, Bihar, India"
                className="min-h-[44px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
            </div>
          </div>

          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
            <div>
              <label className="mb-1 block text-xs font-medium text-[#141923] dark:text-[#E8EEF5]">
                Role / Exam / Focus
              </label>
              <input
                type="text"
                value={draft.examFocus}
                onChange={(e) => setDraft({ ...draft, examFocus: e.target.value })}
                placeholder="e.g., Shop owner, Developer, Class 12, BPSC"
                className="min-h-[44px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
            </div>

            <div>
              <label className="mb-1 block text-xs font-medium text-[#141923] dark:text-[#E8EEF5]">
                Daily available hours
              </label>
              <input
                type="text"
                value={draft.dailyHours}
                onChange={(e) => setDraft({ ...draft, dailyHours: e.target.value })}
                placeholder="e.g., 4 hours"
                className="min-h-[44px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
              />
            </div>
          </div>

          <div>
            <label className="mb-1 block text-xs font-medium text-[#141923] dark:text-[#E8EEF5]">
              Topics / Skills / Subjects
            </label>
            <input
              type="text"
              value={draft.subjects}
              onChange={(e) => setDraft({ ...draft, subjects: e.target.value })}
              placeholder="e.g., Coding, Business, Finance, Physics, English"
              className="min-h-[44px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
            />
          </div>

          <div>
            <label className="mb-1 block text-xs font-medium text-[#141923] dark:text-[#E8EEF5]">
              Reply language
            </label>
            <select
              value={draft.language}
              onChange={(e) =>
                setDraft({
                  ...draft,
                  language: e.target.value as StudentProfile["language"],
                })
              }
              className="min-h-[44px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
            >
              <option value="auto">Auto (Match my message)</option>
              <option value="english">English</option>
              <option value="hinglish">Simple Hinglish</option>
              <option value="hindi">Hindi (Devanagari)</option>
            </select>
          </div>

          <div>
            <label className="mb-1 block text-xs font-medium text-[#141923] dark:text-[#E8EEF5]">
              Goals for the next 6 months
            </label>
            <textarea
              rows={3}
              value={draft.goals}
              onChange={(e) => setDraft({ ...draft, goals: e.target.value })}
              placeholder="e.g., Launch a small business, learn Python, save ₹30k, clear an exam"
              className="w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3.5 py-2.5 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
            />
          </div>

          <div className="flex items-center justify-end gap-2.5 pt-2">
            <button
              type="button"
              onClick={onClose}
              className="min-h-[44px] rounded-xl border border-[#DDE2E8] px-4 py-2 text-sm font-medium text-[#525C6E] hover:bg-[#EDF0F4] dark:border-[#283140] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
            >
              Cancel
            </button>
            <button
              type="submit"
              className="min-h-[44px] rounded-xl bg-[#0F5C6E] px-5 py-2 text-sm font-medium text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117] dark:hover:bg-[#52B6CA]"
            >
              Save Profile
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
