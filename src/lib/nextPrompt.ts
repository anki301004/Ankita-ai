/**
 * Extracts an optional trailing AI-generated "Next prompt: ..." recommendation line
 * and decides whether a follow-up recommendation is actually warranted.
 */

const NEXT_PROMPT_REGEX =
  /(?:^|\n)[ \t]*(?:>|[-*•]\s*)?(?:\*{1,2}|_{1,2})?(?:next|recommended|suggested)\s+(?:follow-up\s+)?prompt(?:\*{1,2}|_{1,2})?[ \t]*:[ \t]*(?:\*{1,2}|_{1,2})?[ \t]*(.+?)[ \t]*(?:\*{1,2}|_{1,2})?[ \t]*\s*$/i;

const NONE_SENTINEL_REGEX = /^(?:none|n\/a|na|no|nothing|skip|-|\.)+$/i;

const TRIVIAL_USER_REGEX =
  /^(?:hi+|hello+|hey+|namaste|namaskar|good\s+(?:morning|afternoon|evening|night)|ok(?:ay)?|k|thanks?|thank\s+you|thx|shukriya|dhanyawad|got\s+it|cool|nice|great|awesome|bye+|goodbye|see\s+you|yes|no|yep|nope|sure|fine|done|stop|cancel|haan|nahi|theek\s+hai|accha|achha)[\s!.,?]*$/i;

const SIMPLE_LOCAL_COMMAND_SKIP =
  /\b(?:timer|alarm|reminder|note|saved|deleted|cleared|opened|opening|calculator|calc|result|time\s+is|today\s+is|date\s+is|here\s+are\s+your|copied)\b/i;

function cleanPromptText(raw: string): string {
  return raw
    .replace(/^\*{1,2}|_{1,2}/g, "")
    .replace(/^["'`“”]+|["'`“”]+$/g, "")
    .replace(/\*{1,2}$|_{1,2}$/g, "")
    .replace(/\s+/g, " ")
    .trim();
}

export function parseNextPrompt(rawContent: string): {
  body: string;
  prompt: string | null;
} {
  if (!rawContent) return { body: "", prompt: null };
  const match = rawContent.match(NEXT_PROMPT_REGEX);
  if (!match || typeof match.index !== "number") {
    return { body: rawContent, prompt: null };
  }
  const cleanedPrompt = cleanPromptText(match[1]);
  const body = rawContent.slice(0, match.index).trimEnd();
  if (
    !cleanedPrompt ||
    cleanedPrompt.length < 6 ||
    NONE_SENTINEL_REGEX.test(cleanedPrompt)
  ) {
    return { body: body || rawContent, prompt: null };
  }
  return {
    body: body || rawContent,
    prompt: cleanedPrompt.slice(0, 140),
  };
}

function isSubstantialActionableReply(body: string): boolean {
  if (!body) return false;
  const trimmed = body.trim();
  const hasCodeBlock = /```[\s\S]+?```/.test(trimmed);
  const hasTable = /\|.+\|\n\|[-:\s|]+\|/.test(trimmed);
  const hasNumberedSteps = /(?:^|\n)\s*1\.\s+.+\n\s*2\.\s+/m.test(trimmed);
  const hasBulletList = (trimmed.match(/(?:^|\n)\s*[-*•]\s+/g) || []).length >= 3;

  if (hasCodeBlock || hasTable || hasNumberedSteps) return true;
  if (hasBulletList && trimmed.length >= 220) return true;
  return trimmed.length >= 380;
}

export function inferNextPrompt(
  rawContent: string,
  previousUserText = "",
  isLocalCommand = false
): string | null {
  const userClean = previousUserText.trim();
  const bodyClean = rawContent.trim();

  if (!bodyClean) return null;
  if (userClean && TRIVIAL_USER_REGEX.test(userClean)) return null;

  const combined = `${userClean}\n${bodyClean}`.toLowerCase();

  if (isLocalCommand) {
    // Only recommend follow-ups for local commands where a next action clearly helps
    if (/\bweak topic\b/.test(combined) && /added|tracked|saved/i.test(bodyClean)) {
      return "Quiz me on this weak topic with 3 quick questions";
    }
    if (/\bweather\b/.test(combined) && bodyClean.length > 60) {
      return "Give me a quick plan for today based on this weather";
    }
    if (SIMPLE_LOCAL_COMMAND_SKIP.test(bodyClean) || bodyClean.length < 180) {
      return null;
    }
  }

  // Only suggest when the reply is substantial/actionable — never spam short answers
  if (!isSubstantialActionableReply(bodyClean)) {
    return null;
  }

  if (
    /```|\bfunction\b|\bconst\b|\bdef\b|\bpython\b|\bjavascript\b|\btypescript\b|\bbug\b|\berror\b/.test(
      combined
    )
  ) {
    return "Add error handling and show a practical test case for this code";
  }
  if (
    /\bemail\b|\bresume\b|\bcover letter\b|\bapplication\b|\bdraft\b|\bessay\b|\bletter\b/.test(
      combined
    )
  ) {
    return "Rewrite this in a sharper, more natural tone";
  }
  if (
    /\bbudget\b|\bsave\b|\bmoney\b|\binvest\b|\bsip\b|\brupee\b|₹|\bexpense\b/.test(
      combined
    )
  ) {
    return "Turn this into a realistic monthly savings table in ₹";
  }
  if (
    /\bbusiness\b|\bshop\b|\bcustomer\b|\bmarketing\b|\bwhatsapp\b|\bsell\b|\blaunch\b/.test(
      combined
    )
  ) {
    return "Write a ready-to-send customer message and 3-day launch plan";
  }
  if (
    /\btimetable\b|\bschedule\b|\bplan\b|\broutine\b|\bweekly\b|\bdaily\b/.test(
      combined
    )
  ) {
    return "Break down the first block into 15-minute action steps";
  }
  if (
    /\bworkout\b|\bdiet\b|\bsleep\b|\bhealth\b|\bhabit\b/.test(combined)
  ) {
    return "Make this a simple 7-day habit tracker I can follow daily";
  }
  if (
    /\bformula\b|\bchapter\b|\bexam\b|\btheorem\b|\bphysics\b|\bmaths\b|\bchemistry\b/.test(
      combined
    )
  ) {
    return "Quiz me on this with 3 quick active-recall questions";
  }
  if (/\bcompare\b|\bvs\b|\bpros\b|\bcons\b|\bresearch\b/.test(combined)) {
    return "Give me a clear final recommendation with the top 3 reasons";
  }

  return null;
}

export function extractOptionalNextPrompt(
  rawContent: string,
  previousUserText = "",
  isLocalCommand = false
): { body: string; nextPrompt: string | null } {
  const parsed = parseNextPrompt(rawContent);
  const userClean = previousUserText.trim();

  if (parsed.prompt && !TRIVIAL_USER_REGEX.test(userClean)) {
    return {
      body: parsed.body,
      nextPrompt: parsed.prompt,
    };
  }

  return {
    body: parsed.body,
    nextPrompt: inferNextPrompt(parsed.body, previousUserText, isLocalCommand),
  };
}

/** @deprecated Use extractOptionalNextPrompt instead. */
export const extractOrInferNextPrompt = extractOptionalNextPrompt;
