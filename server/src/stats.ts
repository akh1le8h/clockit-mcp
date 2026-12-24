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

export interface Streak {
  habit: string;
  days: number;
  best: number;
  last: string;
}

export const NO_PHONE_FIRST = "No phone in the first 30 min";

/** Days in a row that have it. `latest` is the newest day that could have it: a day not known yet doesn't end a streak. */
function streak(habit: string, dates: Set<string>, latest: string): Streak | null {
  if (!dates.size) return null;
  const sorted = [...dates].sort();
  let best = 0;
  let run = 0;
  let previous = "";
  for (const date of sorted) {
    run = previous && addDays(previous, 1) === date ? run + 1 : 1;
    best = Math.max(best, run);
    previous = date;
  }
  return { habit, days: previous >= latest ? run : 0, best, last: previous };
}

export function streaks(hub: Hub, routines: Map<string, Routine>, facts: Map<string, DayFacts>): Streak[] {
  const now = today(hub);
  // Today isn't over, and the agent often sorts yesterday some time today. So a streak still runs when it has the
  // newest sorted day before today, as long as that is recent.
  const settled = [...routines.keys()].filter((date) => date < now).at(-1) ?? now;
  const recent = addDays(now, -2);
  const latest = settled < recent ? recent : settled;
  const habits = new Map<string, { name: string; dates: Set<string> }>();
  for (const [date, routine] of routines) {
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
  const found = [streak(NO_PHONE_FIRST, quiet, addDays(now, -1)), ...[...habits.values()].map((habit) => streak(habit.name, habit.dates, latest))];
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

  const parts: RoutineStats["parts"] = [];
  const last = to < now ? to : now;
  for (let start = from; start <= last; ) {
    const end = period === "week" ? start : period === "month" ? calendarPeriod("week", 0, start).to : calendarPeriod("month", 0, start).to;
    const cut = end > to ? to : end;
    const some = between(start, cut);
    parts.push({ from: start, to: cut, sorted_days: some.length, totals: total(some) });
    start = addDays(cut, 1);
  }

  return {
    from,
    to,
    days_so_far: daysBetween(from, last) + 1,
    sorted_days: routines.length,
    totals: total(routines),
    per_sorted_day: average(routines),
    before: previous.length ? { ...earlier, sorted_days: previous.length, per_sorted_day: average(previous) } : null,
    planned,
    streaks: streaks(hub, all, factsBetween(hub, addDays(now, -KEEP_DAYS), now)),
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
