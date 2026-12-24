import { DAY } from "./util.ts";

/**
 * Local time, in the phone's zone. Dates are "YYYY-MM-DD", clock times "HH:MM", and local times
 * "YYYY-MM-DDTHH:MM", so all of them sort as text.
 */

export const WEEKDAYS = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"] as const;
export type Weekday = (typeof WEEKDAYS)[number];
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

const formats = new Map<string, Intl.DateTimeFormat>();

function format(zone: string): Intl.DateTimeFormat {
  let found = formats.get(zone);
  if (!found) {
    found = new Intl.DateTimeFormat("en-US", {
      timeZone: zone,
      hourCycle: "h23",
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
      second: "2-digit",
    });
    if (formats.size > 20) formats.clear();
    formats.set(zone, found);
  }
  return found;
}

export function isZone(zone: unknown): zone is string {
  if (typeof zone !== "string" || zone.length > 64 || !/^[A-Za-z][A-Za-z0-9_+\-/]*$/.test(zone)) return false;
  try {
    format(zone);
    return true;
  } catch {
    return false;
  }
}

/** How far the zone is ahead of UTC at that instant, in milliseconds. */
function offset(at: number, zone: string): number {
  const part: Record<string, number> = {};
  for (const { type, value } of format(zone).formatToParts(at)) part[type] = Number(value);
  const wall = Date.UTC(part.year!, part.month! - 1, part.day!, part.hour!, part.minute!, part.second!);
  return wall - Math.floor(at / 1000) * 1000;
}

/** "2026-12-14T07:12" */
export const toLocal = (at: number, zone: string) => new Date(at + offset(at, zone)).toISOString().slice(0, 16);
export const toDate = (at: number, zone: string) => toLocal(at, zone).slice(0, 10);
export const toClock = (at: number, zone: string) => toLocal(at, zone).slice(11);

/**
 * The instant of a local time. A time that doesn't exist (clocks going forward) is the first instant after the
 * gap, one that occurs twice is the first of the two.
 */
export function fromLocal(local: string, zone: string): number {
  const wall = Date.parse(local.slice(0, 16) + ":00Z");
  const before = offset(wall - DAY, zone);
  const after = offset(wall + DAY, zone);
  const hits = [wall - before, wall - after].filter((at) => at + offset(at, zone) === wall);
  if (hits.length) return Math.min(...hits);
  let low = wall - DAY;
  let high = wall + DAY;
  while (high - low > 1) {
    const middle = Math.floor((low + high) / 2);
    if (offset(middle, zone) === before) low = middle;
    else high = middle;
  }
  return high;
}

export const startOf = (date: string, zone: string) => fromLocal(date + "T00:00", zone);

export function isDate(value: unknown): value is string {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const at = Date.parse(value + "T00:00:00Z");
  return !Number.isNaN(at) && new Date(at).toISOString().slice(0, 10) === value;
}

export const isClock = (value: unknown): value is string => typeof value === "string" && /^([01]\d|2[0-3]):[0-5]\d$/.test(value);

export const isLocal = (value: unknown): value is string =>
  typeof value === "string" && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(value) && isDate(value.slice(0, 10)) && isClock(value.slice(11));

export const addDays = (date: string, days: number) =>
  new Date(Date.parse(date + "T00:00:00Z") + days * DAY).toISOString().slice(0, 10);

export const daysBetween = (from: string, to: string) => Math.round((Date.parse(to + "T00:00:00Z") - Date.parse(from + "T00:00:00Z")) / DAY);

export const weekday = (date: string): Weekday => WEEKDAYS[(new Date(date + "T00:00:00Z").getUTCDay() + 6) % 7]!;

export const shortDay = (day: Weekday) => day[0]!.toUpperCase() + day.slice(1);

/** "Mon 14 Dec" */
export const plainDate = (date: string) => `${shortDay(weekday(date))} ${Number(date.slice(8))} ${MONTHS[Number(date.slice(5, 7)) - 1]}`;

/** "Mon 14 Dec 07:12" */
export function plainTime(at: number, zone: string): string {
  const local = toLocal(at, zone);
  return `${plainDate(local.slice(0, 10))} ${local.slice(11)}`;
}

/** "1 hour 30 minutes" */
export function duration(minutes: number): string {
  const hours = Math.floor(minutes / 60);
  const rest = minutes % 60;
  const parts: string[] = [];
  if (hours) parts.push(`${hours} ${hours === 1 ? "hour" : "hours"}`);
  if (rest || !hours) parts.push(`${rest} ${rest === 1 ? "minute" : "minutes"}`);
  return parts.join(" ");
}

/** "4h 12m" */
export function short(ms: number): string {
  const minutes = Math.round(ms / 60_000);
  return minutes < 60 ? `${minutes}m` : `${Math.floor(minutes / 60)}h ${String(minutes % 60).padStart(2, "0")}m`;
}

/** The date of an all-day event. Android gives those in UTC, other sources in local time: midnight tells which. */
export function calendarDate(at: number, zone: string): string {
  const utc = new Date(at).toISOString();
  return utc.slice(11, 16) === "00:00" ? utc.slice(0, 10) : toDate(at, zone);
}
