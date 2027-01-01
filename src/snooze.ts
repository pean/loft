// When snoozed mail comes back. The choices are few and fixed; times are
// local, written as `YYYY-MM-DDTHH:MM`, which is also how the label in Gmail
// says it (see src-tauri/src/snooze.rs).

export type When = "later" | "tomorrow" | "weekend" | "week" | "date";

export interface Choice {
  id: When;
  name: string;
  /** Where it comes back; null for "Pick a date", which asks. */
  at: Date | null;
}

const MORNING = 8;
const LATER_HOURS = 3;

const pad = (n: number) => String(n).padStart(2, "0");

/** `2027-01-02T08:00`, in local time. */
export function stamp(d: Date): string {
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function morning(now: Date, daysAhead: number): Date {
  return new Date(now.getFullYear(), now.getMonth(), now.getDate() + daysAhead, MORNING, 0);
}

/** A day, picked in the date field (`YYYY-MM-DD`), at 08:00. */
export function onDate(day: string): Date | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day);
  if (!m) return null;
  const d = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), MORNING, 0);
  return Number.isNaN(d.getTime()) || stamp(d).slice(0, 10) !== day ? null : d;
}

/**
 * What can be chosen now: always the same five, also when two of them are the
 * same day. The weekend is the coming Saturday, on a Saturday the Sunday, and
 * on a Sunday the next one.
 */
export function choices(now: Date = new Date()): Choice[] {
  const dow = now.getDay(); // 0 = Sunday
  return [
    { id: "later", name: "Later today", at: new Date(now.getTime() + LATER_HOURS * 3600 * 1000) },
    { id: "tomorrow", name: "Tomorrow", at: morning(now, 1) },
    { id: "weekend", name: dow === 0 ? "Next weekend" : "This weekend", at: morning(now, dow === 6 ? 1 : 6 - dow) },
    { id: "week", name: "Next week", at: morning(now, dow === 0 ? 1 : 8 - dow) },
    { id: "date", name: "Pick a date…", at: null },
  ];
}

/** "Tomorrow 08:00", "Thu 14:30", "Mon 4 Jan 08:00": when it comes back, for rows and notes. */
export function describe(until: string, now: Date = new Date()): string {
  const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/.exec(until);
  if (!m) return until;
  const at = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), Number(m[4]), Number(m[5]));
  const time = `${m[4]}:${m[5]}`;
  const days = Math.round((new Date(at.getFullYear(), at.getMonth(), at.getDate()).getTime()
    - new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()) / 86400000);
  if (days <= 0) return `Today ${time}`;
  if (days === 1) return `Tomorrow ${time}`;
  if (days < 7) return `${at.toLocaleDateString("en-GB", { weekday: "short" })} ${time}`;
  const date = at.toLocaleDateString("en-GB", { weekday: "short", day: "numeric", month: "short", ...(at.getFullYear() === now.getFullYear() ? {} : { year: "numeric" }) });
  return `${date.replace(",", "")} ${time}`;
}
