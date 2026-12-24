import { type Device, laptopsOf } from "./devices.ts";
import type { Hub } from "./hub.ts";
import { addDays, startOf, toDate } from "./time.ts";
import { clock, HOUR, MINUTE, Problem } from "./util.ts";

/** When the laptops were in use, from the once-a-minute posts of the laptop script. */

export type Span = [from: number, to: number];

const KEEP = 48 * HOUR;
/** Beats closer together than this belong to one stretch of use. */
const JOIN = 3 * MINUTE;
/** The longest stretch that may be delivered late. */
const MAX_LATE = 12 * HOUR;
const CLOCK_TOLERANCE = 2 * MINUTE;
const TELL_PHONE_EVERY = 5 * MINUTE;

/** Sorted, with those joined that overlap, touch, or are less than `gap` apart. */
export function merge(spans: Span[], gap = 0): Span[] {
  const merged: Span[] = [];
  for (const [from, to] of [...spans].sort((a, b) => a[0] - b[0])) {
    const last = merged.at(-1);
    if (last && (from <= last[1] || from - last[1] < gap)) last[1] = Math.max(last[1], to);
    else merged.push([from, to]);
  }
  return merged;
}

export const clip = (spans: Span[], from: number, to: number): Span[] =>
  spans.filter((span) => span[1] >= from && span[0] <= to).map(([a, b]): Span => [Math.max(a, from), Math.min(b, to)]);

export const length = (spans: Span[]) => spans.reduce((sum, [from, to]) => sum + to - from, 0);

const stored = (hub: Hub, id: string): Span[] => {
  const row = hub.db.row<{ json: string }>("SELECT json FROM laptop_use WHERE device_id = ?", id);
  return row ? (JSON.parse(row.json) as Span[]) : [];
};

/** The last 48 hours on all laptops, merged. */
export function laptopSpans(hub: Hub): Span[] {
  const now = clock.now();
  const all = hub.db.rows<{ json: string }>("SELECT json FROM laptop_use").flatMap((row) => JSON.parse(row.json) as Span[]);
  return clip(merge(all), now - KEEP, now);
}

export function beat(hub: Hub, laptop: Device, body: Record<string, unknown>): void {
  const number = (value: unknown) => (typeof value === "number" && Number.isFinite(value) ? value : null);
  const now = clock.now();
  const at = number(body.at);
  const idle = number(body.idle_s);
  if (at === null || idle === null || idle < 0) throw new Problem("invalid", "Send at (milliseconds) and idle_s (seconds).");
  // Our clock counts. A laptop clock that is off is off by as much for `since`.
  const shift = Math.abs(at - now) > CLOCK_TOLERANCE ? now - at : 0;
  const active = Math.round(Math.min(at + shift, now) - Math.min(idle * 1000, KEEP));
  // Without `since` this is one moment. With it, a stretch of use that couldn't be delivered earlier.
  const since = number(body.since);
  const start = since === null ? active : Math.round(Math.min(active, Math.max(since + shift, active - MAX_LATE)));

  const before = laptopSpans(hub);
  const own = stored(hub, laptop.id);
  // More than the last stretch growing longer: a new one begins, or an old one arrives late. While a laptop is in use,
  // every beat has a `since`, so that alone says nothing.
  const last = own.at(-1);
  const news = !last || start < last[0] || start - last[1] >= JOIN;
  const kept = clip(merge([...own, [start, active]], JOIN), now - KEEP, now);
  hub.db.run("INSERT OR REPLACE INTO laptop_use (device_id, json) VALUES (?, ?)", laptop.id, JSON.stringify(kept));

  // The time that is new, whichever laptop it came from, goes to the day it was on.
  const zone = hub.zone;
  const after = laptopSpans(hub);
  for (let date = toDate(start - JOIN, zone); date <= toDate(active, zone); date = addDays(date, 1)) {
    const from = startOf(date, zone);
    const to = startOf(addDays(date, 1), zone);
    const added = length(clip(after, from, to)) - length(clip(before, from, to));
    if (added > 0) {
      hub.db.run("INSERT INTO laptop_days (date, ms) VALUES (?, ?) ON CONFLICT (date) DO UPDATE SET ms = ms + excluded.ms", date, added);
    }
  }

  if (news || now - (hub.db.get<number>("laptop_told") ?? 0) >= TELL_PHONE_EVERY) hub.tellOfLaptop();
}

export const laptopMessage = (hub: Hub) => ({ type: "laptop", intervals: laptopSpans(hub) });

export const laptopInUse = (hub: Hub): boolean => laptopSpans(hub).some(([, to]) => clock.now() - to < JOIN);

export function laptopDays(hub: Hub, from: string, to: string): Map<string, number> {
  const rows = hub.db.rows<{ date: string; ms: number }>("SELECT date, ms FROM laptop_days WHERE date BETWEEN ? AND ?", from, to);
  return new Map(rows.map((row) => [row.date, row.ms]));
}

export function forgetOldUse(hub: Hub, now: number): void {
  const known = new Set(laptopsOf(hub).map((laptop) => laptop.id));
  for (const { device_id, json } of hub.db.rows<{ device_id: string; json: string }>("SELECT device_id, json FROM laptop_use")) {
    const kept = known.has(device_id) ? clip(JSON.parse(json) as Span[], now - KEEP, now) : [];
    if (!kept.length) hub.db.run("DELETE FROM laptop_use WHERE device_id = ?", device_id);
    else if (JSON.stringify(kept) !== json) hub.db.run("UPDATE laptop_use SET json = ? WHERE device_id = ?", JSON.stringify(kept), device_id);
  }
}
