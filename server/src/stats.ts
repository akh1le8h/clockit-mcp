import { type DayFacts, factsBetween } from "./facts.ts";
import type { Hub } from "./hub.ts";
import { type Category, KEEP_DAYS, type Routine, routinesBetween, type Split } from "./routine.ts";
import { addDays, daysBetween, toDate, weekday, WEEKDAYS } from "./time.ts";
import { clock, MINUTE } from "./util.ts";

/** Numbers over many days. Only sorted days count, and every answer says how many there are. */

export type RoutinePeriod = "week" | "month" | "year";

export const today = (hub: Hub) => toDate(clock.now(), hub.zone);

/** The calendar week (from Monday), month or year, `back` periods ago. `to` is its last day, also when that is still ahead. */
export function calendarPeriod(period: RoutinePeriod, back: number, now: string): { from: string; to: string } {
  if (period === "week") {
    const from = addDays(now, -WEEKDAYS.indexOf(weekday(now)) - 7 * back);
    return { from, to: addDays(from, 6) };
  }
  const year = Number(now.slice(0, 4));
  if (period === "year") return { from: `${year - back}-01-01`, to: `${year - back}-12-31` };
  const months = year * 12 + Number(now.slice(5, 7)) - 1 - back;
  const first = (count: number) => `${Math.floor(count / 12)}-${String((count % 12) + 1).padStart(2, "0")}-01`;
  return { from: first(months), to: addDays(first(months + 1), -1) };
}

export type ScreenPeriod = "today" | "yesterday" | "week" | "month" | "3m" | "6m" | "1y";

/**
 * The same periods as on the phone's Screen time page, so that both show the same numbers: the current calendar week or
 * month, 13 weeks, 6 or 12 months, all of them ending now. `step` is what one part of it is.
 */
export function screenPeriod(period: ScreenPeriod, now: string): { from: string; to: string; step: "day" | "week" | "month" } {
  if (period === "yesterday") return { from: addDays(now, -1), to: addDays(now, -1), step: "day" };
  const from = {
    today: () => now,
    week: () => calendarPeriod("week", 0, now).from,
    month: () => calendarPeriod("month", 0, now).from,
    "3m": () => calendarPeriod("week", 12, now).from,
    "6m": () => calendarPeriod("month", 5, now).from,
    "1y": () => calendarPeriod("month", 11, now).from,
  }[period]();
  return { from, to: now, step: period === "3m" ? "week" : period === "6m" || period === "1y" ? "month" : "day" };
}

/** Cuts a stretch of days into days, calendar weeks or calendar months. The first and last may be shorter. */
export function partsOf(from: string, to: string, step: "day" | "week" | "month"): { from: string; to: string }[] {
  const parts: { from: string; to: string }[] = [];
  for (let start = from; start <= to; ) {
    const end = step === "day" ? start : calendarPeriod(step, 0, start).to;
    parts.push({ from: start, to: end > to ? to : end });
    start = addDays(end, 1);
  }
  return parts;
}

export interface Streak {
  habit: string;
  days: number;
  best: number;
  last: string;
}

export const NO_PHONE_FIRST = "No phone in the first 30 min";

/**
 * Days in a row that have it, up to `end`. As on the phone, the latest run counts if it reaches into the last seven
 * days, so that a day not sorted yet or a free weekend doesn't hide it.
 */
function streak(habit: string, dates: Set<string>, end: string): Streak | null {
  let best = 0;
  let run = 0;
  let last = "";
  for (const date of [...dates].filter((day) => day <= end).sort()) {
    run = last && addDays(last, 1) === date ? run + 1 : 1;
    best = Math.max(best, run);
    last = date;
  }
  return last ? { habit, days: last >= addDays(end, -6) ? run : 0, best, last } : null;
}

export function streaks(routines: Map<string, Routine>, facts: Map<string, DayFacts>, end: string): Streak[] {
  const habits = new Map<string, { name: string; dates: Set<string> }>();
  for (const [date, routine] of routines) {
    if (date > end) continue;
    for (const block of routine.blocks) {
      if (!block.habit || block.plan?.result === "missed") continue;
      const key = block.habit.toLowerCase();
      const habit = habits.get(key) ?? { name: block.habit, dates: new Set<string>() };
      habit.name = block.habit;
      habit.dates.add(date);
      habits.set(key, habit);
    }
  }
  const quiet = new Set<string>();
  for (const [date, day] of facts) if (day.first_unlock !== null && day.first_30_min_ms < 2 * MINUTE) quiet.add(date);
  const found = [...[...habits.values()].map((habit) => streak(habit.name, habit.dates, end)), streak(NO_PHONE_FIRST, quiet, end)];
  return found.filter((one) => one !== null).sort((a, b) => b.days - a.days || b.best - a.best);
}

export interface RoutineStats {
  from: string;
  to: string;
  days_so_far: number;
  sorted_days: number;
  totals: Split;
  per_sorted_day: Split;
  before: { from: string; to: string; sorted_days: number; per_sorted_day: Split } | null;
  planned: { total: number; done: number; moved: number; missed: number };
  streaks: Streak[];
  top_wasted_apps: { name: string; minutes: number }[];
  parts: { from: string; to: string; sorted_days: number; totals: Split }[];
}

const CATEGORY_LIST: Category[] = ["productive", "personal", "wasted"];

function total(routines: Routine[]): Split {
  const split: Split = { productive: 0, personal: 0, wasted: 0 };
  for (const routine of routines) for (const category of CATEGORY_LIST) split[category] += routine.totals[category];
  return split;
}

function average(routines: Routine[]): Split {
  const split = total(routines);
  for (const category of CATEGORY_LIST) split[category] = routines.length ? Math.round(split[category] / routines.length) : 0;
  return split;
}

export function routineStats(hub: Hub, period: RoutinePeriod, back: number): RoutineStats {
  const now = today(hub);
  const { from, to } = calendarPeriod(period, back, now);
  const earlier = calendarPeriod(period, back + 1, now);
  const all = routinesBetween(hub, addDays(now, -KEEP_DAYS), now);
  const between = (first: string, last: string) => [...all].filter(([date]) => date >= first && date <= last).map(([, routine]) => routine);
  const routines = between(from, to);
  const previous = between(earlier.from, earlier.to);

  const planned = { total: 0, done: 0, moved: 0, missed: 0 };
  const wasted = new Map<string, number>();
  for (const block of routines.flatMap((routine) => routine.blocks)) {
    if (block.plan) {
      planned.total += 1;
      planned[block.plan.result] += 1;
    }
    for (const app of block.apps) wasted.set(app.name, (wasted.get(app.name) ?? 0) + app.wasted);
  }

  const last = to < now ? to : now;
  const parts = partsOf(from, last, period === "week" ? "day" : period === "month" ? "week" : "month").map((part) => {
    const some = between(part.from, part.to);
    return { ...part, sorted_days: some.length, totals: total(some) };
  });

  return {
    from,
    to,
    days_so_far: daysBetween(from, last) + 1,
    sorted_days: routines.length,
    totals: total(routines),
    per_sorted_day: average(routines),
    before: previous.length ? { ...earlier, sorted_days: previous.length, per_sorted_day: average(previous) } : null,
    planned,
    streaks: streaks(all, factsBetween(hub, addDays(now, -KEEP_DAYS), now), last),
    top_wasted_apps: [...wasted]
      .filter(([, minutes]) => minutes > 0)
      .sort((a, b) => b[1] - a[1])
      .slice(0, 10)
      .map(([name, minutes]) => ({ name, minutes })),
    parts,
  };
}

/** Names of habits used lately, so that the agent keeps using the same ones. */
export function recentHabits(routines: Map<string, Routine>): string[] {
  const names = new Map<string, string>();
  for (const routine of routines.values()) for (const block of routine.blocks) if (block.habit) names.set(block.habit.toLowerCase(), block.habit);
  return [...names.values()].slice(-20);
}
