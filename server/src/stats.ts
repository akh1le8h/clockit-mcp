import { choicesOf } from "./apps.ts";
import { type DayFacts, factsBetween } from "./facts.ts";
import type { Hub } from "./hub.ts";
import { KEEP_DAYS, type Routine, routinesBetween } from "./routine.ts";
import { addDays, daysBetween, toDate, weekday, WEEKDAYS } from "./time.ts";
import { categoryOf, type Choices, dayTime, inMinutes, nothing, type Sum } from "./totals.ts";
import { clock, MINUTE } from "./util.ts";

/** Numbers over many days. Averages are over the days with any data, and every answer says how many there are. */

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
  /** Days with app time or a routine. The averages are over these. */
  days_with_data: number;
  sorted_days: number;
  totals: Sum;
  per_day: Sum;
  before: { from: string; to: string; days_with_data: number; per_day: Sum } | null;
  planned: { total: number; done: number; moved: number; missed: number };
  streaks: Streak[];
  top_wasted_apps: { name: string; minutes: number }[];
  parts: { from: string; to: string; days_with_data: number; totals: Sum }[];
}

const PARTS = ["productive", "personal", "wasted", "depends"] as const;

/** From milliseconds a day to minutes. Only the result is rounded. */
function total(days: Sum[], divide = 1): Sum {
  const sum = nothing();
  for (const part of PARTS) sum[part] = Math.floor(days.reduce((ms, day) => ms + day[part], 0) / divide);
  return inMinutes(sum);
}

const average = (days: Sum[]) => total(days, days.length || 1);

/** All the time in apps the owner calls a waste, and what the agent judged so in those that depend. As in the app's Stats. */
function wastedApps(facts: DayFacts[], routines: Routine[], choices: Choices): { name: string; minutes: number }[] {
  const judged = new Map<string, number>();
  for (const block of routines.flatMap((routine) => routine.blocks)) {
    // Where the owner corrected it, the agent's word on single apps is void.
    if (block.by === "agent") for (const app of block.apps) judged.set(app.name, (judged.get(app.name) ?? 0) + app.wasted * MINUTE);
  }
  const apps = new Map<string, { name: string; ms: number }>();
  for (const { pkg, name, ms } of facts.flatMap((day) => day.apps)) if (pkg !== "other") apps.set(pkg, { name, ms: (apps.get(pkg)?.ms ?? 0) + ms });
  return [...apps]
    .map(([pkg, { name, ms }]) => {
      const category = categoryOf(choices, pkg);
      const wasted = category === "wasted" ? ms : category === "depends" ? Math.min(judged.get(name) ?? 0, ms) : 0;
      return { name, minutes: Math.round(wasted / MINUTE) };
    })
    .filter(({ minutes }) => minutes > 0)
    .sort((a, b) => b.minutes - a.minutes)
    .slice(0, 10);
}

export function routineStats(hub: Hub, period: RoutinePeriod, back: number): RoutineStats {
  const now = today(hub);
  const { from, to } = calendarPeriod(period, back, now);
  const earlier = calendarPeriod(period, back + 1, now);
  const choices = choicesOf(hub);
  const oldest = addDays(now, -KEEP_DAYS);
  const routines = routinesBetween(hub, oldest, now);
  const facts = factsBetween(hub, oldest, now);
  const within = <T>(all: Map<string, T>, first: string, last: string) => [...all].filter(([date]) => date >= first && date <= last);
  const between = (first: string, last: string): Sum[] => {
    const dates = new Set([...within(facts, first, last), ...within(routines, first, last)].map(([date]) => date));
    return [...dates].map((date) => dayTime(facts.get(date), routines.get(date)?.blocks ?? [], choices));
  };
  const days = between(from, to);
  const previous = between(earlier.from, earlier.to);
  const sorted = within(routines, from, to).map(([, routine]) => routine);

  const planned = { total: 0, done: 0, moved: 0, missed: 0 };
  for (const { plan } of sorted.flatMap((routine) => routine.blocks)) {
    if (!plan) continue;
    planned.total += 1;
    planned[plan.result] += 1;
  }

  const last = to < now ? to : now;
  const parts = partsOf(from, last, period === "week" ? "day" : period === "month" ? "week" : "month").map((part) => {
    const some = between(part.from, part.to);
    return { ...part, days_with_data: some.length, totals: total(some) };
  });

  return {
    from,
    to,
    days_so_far: daysBetween(from, last) + 1,
    days_with_data: days.length,
    sorted_days: sorted.length,
    totals: total(days),
    per_day: average(days),
    before: previous.length ? { ...earlier, days_with_data: previous.length, per_day: average(previous) } : null,
    planned,
    streaks: streaks(routines, facts, last),
    top_wasted_apps: wastedApps(within(facts, from, to).map(([, day]) => day), sorted, choices),
    parts,
  };
}

/** Names of habits used lately, so that the agent keeps using the same ones. */
export function recentHabits(routines: Map<string, Routine>): string[] {
  const names = new Map<string, string>();
  for (const routine of routines.values()) for (const block of routine.blocks) if (block.habit) names.set(block.habit.toLowerCase(), block.habit);
  return [...names.values()].slice(-20);
}
