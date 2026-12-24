import { z } from "zod";
import type { Hub } from "./hub.ts";
import { oneLine } from "./util.ts";

/** Day facts: what the phone measured on one day. Kept as they come, within limits. */

const Ms = z.number().min(0).max(100_000_000).transform(Math.round);
const Instant = z.number().min(0).max(8.64e15).transform(Math.round);
const Count = z.number().min(0).max(100_000).transform(Math.round);
const Hours = z.array(Ms).length(24);
const Name = z.string().transform((text) => oneLine(text, 100));
const Package = z.string().min(1).max(200);

export const DayFacts = z.object({
  final: z.boolean().default(false),
  screen_ms: Ms.default(0),
  hours_ms: Hours.default(() => Array<number>(24).fill(0)),
  unlocks: Count.default(0),
  first_unlock: Instant.nullable().default(null),
  last_lock: Instant.nullable().default(null),
  first_30_min_ms: Ms.default(0),
  apps: z
    .array(
      z.object({
        pkg: Package,
        name: Name,
        ms: Ms,
        opens: Count.default(0),
        last_used: Instant.nullable().default(null),
        hours_ms: Hours.optional(),
      }),
    )
    .max(1000)
    .default([])
    .transform((apps) => apps.sort((a, b) => b.ms - a.ms).slice(0, 300)),
  sessions: z
    .array(z.object({ from: Instant, to: Instant, apps: z.array(z.object({ pkg: Package, ms: Ms })).max(200).default([]) }))
    .max(1000)
    .default([]),
});
export type DayFacts = z.output<typeof DayFacts>;

export function saveFacts(hub: Hub, date: string, facts: DayFacts): void {
  const text = JSON.stringify(facts);
  if (hub.db.row<{ json: string }>("SELECT json FROM days WHERE date = ?", date)?.json === text) return;
  hub.db.run("INSERT OR REPLACE INTO days (date, json) VALUES (?, ?)", date, text);
}

export function factsBetween(hub: Hub, from: string, to: string): Map<string, DayFacts> {
  const rows = hub.db.rows<{ date: string; json: string }>("SELECT date, json FROM days WHERE date BETWEEN ? AND ? ORDER BY date", from, to);
  return new Map(rows.map((row) => [row.date, JSON.parse(row.json) as DayFacts]));
}

export const factsOf = (hub: Hub, date: string) => factsBetween(hub, date, date).get(date);

export const CalendarReading = z.object({
  read_at: Instant,
  from: z.string().max(10),
  to: z.string().max(10),
  events: z
    .array(
      z.object({
        id: z.coerce.string().max(200),
        title: z.string().transform((text) => oneLine(text, 200) || "(no title)"),
        start: Instant,
        end: Instant,
        all_day: z.boolean().default(false),
        declined: z.boolean().default(false),
        calendar: Name.nullable().default(null),
      }),
    )
    .max(1000),
});
export type CalendarReading = z.output<typeof CalendarReading>;
