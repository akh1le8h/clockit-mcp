import { z } from "zod";
import { choicesOf } from "./apps.ts";
import { factsOf } from "./facts.ts";
import type { Hub } from "./hub.ts";
import { addDays, startOf, toDate } from "./time.ts";
import { dayTime, inMinutes, type Sum } from "./totals.ts";
import { clock, isId, MINUTE, newId, oneLine, Problem } from "./util.ts";

/**
 * A day as the agent sorted it, with the owner's corrections laid over it. Both are kept apart, so that corrections
 * stick whatever the agent saves later.
 */

export const CATEGORIES = ["productive", "personal", "wasted"] as const;
export type Category = (typeof CATEGORIES)[number];
export const KINDS = ["phone", "work", "body", "meal", "errand", "rest", "other", "unlogged"] as const;
export const RESULTS = ["done", "moved", "missed"] as const;

export type Split = Record<Category, number>;

export interface Block {
  id: string;
  from: number;
  to: number;
  title: string;
  detail: string | null;
  kind: (typeof KINDS)[number];
  /** Minutes the agent judged, or all of them in a correction. App choices come on top: see totals.ts. */
  split: Split;
  apps: { name: string; min: number; wasted: number }[];
  plan: { title: string; result: (typeof RESULTS)[number] } | null;
  habit: string | null;
  by: "agent" | "user";
}

export interface Correction {
  id: string;
  from: number;
  to: number;
  title: string;
  category: Category;
  at: number;
}

export interface Routine {
  sorted_at: number;
  blocks: Block[];
  corrections: Correction[];
}

interface Stored {
  sorted_at: number | null;
  /** What the agent saved, untouched. */
  saved: Block[];
  corrections: Correction[];
}

const MAX_CORRECTIONS = 100;
export const MAX_BLOCKS = 100;
export const KEEP_DAYS = 365;

const NOTHING: Split = { productive: 0, personal: 0, wasted: 0 };
const sum = (split: Split) => split.productive + split.personal + split.wasted;

const read = (hub: Hub, date: string): Stored => {
  const row = hub.db.row<{ json: string }>("SELECT json FROM routines WHERE date = ?", date);
  return row ? (JSON.parse(row.json) as Stored) : { sorted_at: null, saved: [], corrections: [] };
};

function write(hub: Hub, date: string, stored: Stored): void {
  hub.db.run("INSERT OR REPLACE INTO routines (date, updated_at, json) VALUES (?, ?, ?)", date, clock.now(), JSON.stringify(stored));
  // A day that isn't sorted yet has no routine to send. The correction shows once it is.
  if (stored.sorted_at !== null) hub.push(routineMessage(hub, date, lay(stored)!));
}

/** What a day comes to, in minutes. It has app time also when nobody has sorted it. */
export const totalsOf = (hub: Hub, date: string, routine: Routine | null, choices = choicesOf(hub)): Sum =>
  inMinutes(dayTime(factsOf(hub, date), routine?.blocks ?? [], choices));

/** The totals are for older apps. Newer ones work them out, as they do for days without a routine. */
export function routineMessage(hub: Hub, date: string, routine: Routine, choices = choicesOf(hub)) {
  const { depends: _, ...totals } = totalsOf(hub, date, routine, choices);
  return { type: "routine", date, routine: { ...routine, totals } };
}

/** Minutes of a block after part of it was cut away. */
function shrink(block: Block, from: number, to: number): Block {
  const ratio = (to - from) / (block.to - block.from);
  const room = Math.floor((to - from) / MINUTE);
  const split = { ...NOTHING };
  for (const category of CATEGORIES) split[category] = Math.round(block.split[category] * ratio);
  while (sum(split) > room) {
    const largest = CATEGORIES.reduce((a, b) => (split[b] > split[a] ? b : a));
    split[largest] -= 1;
  }
  const apps = block.apps
    .map((app) => ({ name: app.name, min: Math.round(app.min * ratio), wasted: Math.round(app.wasted * ratio) }))
    .filter((app) => app.min > 0);
  return { ...block, from, to, split, apps };
}

/** The phone finds a block by its id, so the pieces of one that is cut again and again need different ones. */
function freeId(blocks: Block[], id: string): string {
  for (let number = 2; ; number++) {
    const free = `${id.slice(0, 59)}_${number}`;
    if (!blocks.some((block) => block.id === free)) return free;
  }
}

function layOne(blocks: Block[], correction: Correction): Block[] {
  const { from, to, title, category } = correction;
  const exact = blocks.find((block) => block.from === from && block.to === to);
  const minutes = Math.floor((to - from) / MINUTE);
  const block: Block = {
    id: exact?.id ?? `b_${correction.id}`.slice(0, 64),
    from,
    to,
    title,
    detail: exact?.detail ?? null,
    kind: exact && exact.kind !== "unlogged" ? exact.kind : "other",
    split: { ...NOTHING, [category]: minutes },
    apps: (exact?.apps ?? []).map((app) => ({ ...app, wasted: category === "wasted" ? app.min : 0 })),
    plan: exact?.plan ?? null,
    habit: exact?.habit ?? null,
    by: "user",
  };
  // "I did go to the gym": the plan the agent took for missed happened after all.
  if (block.plan?.result === "missed" && block.plan.title.toLowerCase() === title.toLowerCase()) block.plan = { ...block.plan, result: "done" };

  const rest = blocks.flatMap((other): Block[] => {
    if (other.to <= from || other.from >= to) return [other];
    const pieces: Block[] = [];
    if (other.from < from) pieces.push(shrink(other, other.from, from));
    if (other.to > to) pieces.push(shrink(other, to, other.to));
    if (pieces.length === 2) {
      // One plan and one habit stay one: with the longer piece.
      const shorter = pieces[0]!.to - pieces[0]!.from < pieces[1]!.to - pieces[1]!.from ? pieces[0]! : pieces[1]!;
      shorter.plan = null;
      shorter.habit = null;
      pieces[1]!.id = freeId(blocks, other.id);
    }
    return pieces;
  });
  return [...rest, block].sort((a, b) => a.from - b.from);
}

function lay(stored: Stored): Routine | null {
  if (stored.sorted_at === null) return null;
  const blocks = [...stored.corrections].sort((a, b) => a.at - b.at).reduce(layOne, stored.saved);
  return { sorted_at: stored.sorted_at, blocks, corrections: stored.corrections };
}

/** Null until the agent has sorted the day. */
export const routineOf = (hub: Hub, date: string): Routine | null => lay(read(hub, date));

export const correctionsOf = (hub: Hub, date: string): Correction[] => read(hub, date).corrections;

export function routinesBetween(hub: Hub, from: string, to: string): Map<string, Routine> {
  const rows = hub.db.rows<{ date: string; json: string }>("SELECT date, json FROM routines WHERE date BETWEEN ? AND ? ORDER BY date", from, to);
  const found = new Map<string, Routine>();
  for (const row of rows) {
    const routine = lay(JSON.parse(row.json) as Stored);
    if (routine) found.set(row.date, routine);
  }
  return found;
}

/** Sorted days since `from` that changed after `after`. */
export function routinesChanged(hub: Hub, from: string, after: number): { date: string; routine: Routine }[] {
  return hub.db
    .rows<{ date: string; json: string }>("SELECT date, json FROM routines WHERE date >= ? AND updated_at >= ? ORDER BY date", from, after)
    .flatMap(({ date, json }) => {
      const routine = lay(JSON.parse(json) as Stored);
      return routine ? [{ date, routine }] : [];
    });
}

/** Dates that can hold a routine or facts: the last 365 days and today. */
export function checkDate(hub: Hub, date: string): void {
  const today = toDate(clock.now(), hub.zone);
  if (date > today) throw new Problem("invalid", `${date} is in the future. Today is ${today}.`);
  if (date < addDays(today, -KEEP_DAYS)) throw new Problem("invalid", `${date} is too long ago. ClockIt keeps ${KEEP_DAYS} days.`);
}

const isSleep = (title: string) => /\b(sleep|sleeping|slept|asleep)\b/i.test(title);

/** Stores what the agent sorted. The corrections stay on top. */
export function saveRoutine(hub: Hub, date: string, blocks: Omit<Block, "id" | "by">[]): Routine {
  checkDate(hub, date);
  const start = startOf(date, hub.zone);
  const end = startOf(addDays(date, 1), hub.zone);
  const now = clock.now();
  const saved = blocks.map((block, index): Block => {
    const wrong = (why: string) => new Problem("invalid", `Block ${index + 1} ("${block.title}") ${why}`);
    if (isSleep(block.title) || (block.habit !== null && isSleep(block.habit))) {
      throw wrong("is about sleep. Time asleep isn't a block: leave it out and start with the first thing after waking up.");
    }
    if (block.to <= block.from) throw wrong("must end after it starts. The end of the day is 24:00.");
    if (block.from < start || block.to > end) throw wrong(`must be inside ${date}, from ${date}T00:00 to ${addDays(date, 1)}T00:00. Cut it at midnight.`);
    if (block.from > now) throw wrong("is in the future. Only sort what has happened.");
    const before = blocks[index - 1];
    if (before && block.from < before.to) throw wrong(`starts before the block ahead of it ends. Blocks must be in order and must not overlap.`);
    const minutes = Math.floor((block.to - block.from) / MINUTE);
    if (sum(block.split) > minutes) throw wrong(`is ${minutes} minutes long, but its split adds up to ${sum(block.split)}.`);
    if (block.kind === "unlogged" && sum(block.split) > 0) throw wrong('is "unlogged", so its split must be empty. If you know what it was, give it another kind.');
    return { ...block, id: newId("b_"), by: "agent" };
  });
  const stored: Stored = { ...read(hub, date), sorted_at: now, saved };
  write(hub, date, stored);
  return lay(stored)!;
}

const CorrectionInput = z.object({
  id: z.string().optional(),
  from: z.number(),
  to: z.number(),
  title: z.string(),
  category: z.enum(CATEGORIES),
  at: z.number().optional(),
});

/** `slack` allows for a phone that has travelled since that day, so that its midnight isn't ours. */
export function correct(hub: Hub, date: string, input: unknown, slack = 0): Routine | null {
  checkDate(hub, date);
  const parsed = CorrectionInput.safeParse(input);
  if (!parsed.success) throw new Problem("invalid", "A correction needs from, to, title and category (productive, personal or wasted).");
  const from = Math.round(parsed.data.from);
  const to = Math.round(parsed.data.to);
  const title = oneLine(parsed.data.title, 80);
  if (!title) throw new Problem("invalid", "The title must not be empty.");
  if (isSleep(title)) throw new Problem("invalid", "Time asleep isn't part of the routine, so it can't be a correction.");
  if (to - from < MINUTE) throw new Problem("invalid", "The end must be after the start.");
  if (from < startOf(date, hub.zone) - slack || to > startOf(addDays(date, 1), hub.zone) + slack) {
    throw new Problem("invalid", `The correction must be inside ${date}. Cut it at midnight and correct both days.`);
  }
  const now = clock.now();
  if (from > now) throw new Problem("invalid", "That is in the future.");
  const id = isId(parsed.data.id) ? parsed.data.id : newId("c_");
  const correction: Correction = { id, from, to, title, category: parsed.data.category, at: Math.min(parsed.data.at ?? now, now) };
  const stored = read(hub, date);
  // The last one to arrive wins. Older ones it covers completely can't show any more.
  const others = stored.corrections.filter((other) => other.id !== id && !(other.from >= from && other.to <= to));
  if (others.length >= MAX_CORRECTIONS) throw new Problem("too_many", `A day can have ${MAX_CORRECTIONS} corrections.`);
  const latest = others.reduce((at, other) => Math.max(at, other.at), 0);
  correction.at = Math.max(correction.at, latest);
  const next = { ...stored, corrections: [...others, correction] };
  write(hub, date, next);
  return lay(next);
}

export const correctionOfOp = (data: Record<string, unknown>): unknown => data.correction ?? data;
