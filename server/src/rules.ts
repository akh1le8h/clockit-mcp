import { z } from "zod";
import { duration, isClock, isDate, plainDate, shortDay, WEEKDAYS } from "./time.ts";
import { isObject, oneLine, Problem } from "./util.ts";

/** docs/RULES.md in code: what a valid rule is, and what it says in plain words. */

const Clock = z.string().refine(isClock, "must be a 24-hour clock time with two digits each, like 07:00").meta({ pattern: "^([01][0-9]|2[0-3]):[0-5][0-9]$" });
const DateText = z.string().refine(isDate, "must be a real date like 2026-12-14").meta({ format: "date" });

export const When = z
  .discriminatedUnion("type", [
    z.object({ type: z.literal("time"), at: Clock.describe("Clock time, HH:MM, 24 hour, in the phone's time zone") }).describe("At a clock time"),
    z
      .object({
        type: z.literal("sleep"),
        after_min: z.int().min(60).max(960).describe("Minutes after sleep starts. 480 is 8 hours"),
        not_before: Clock.default("04:00").describe("Never earlier than this clock time"),
        not_after: Clock.default("12:00").describe("Never later than this clock time. Must be later than not_before"),
      })
      .describe("So long after the owner fell asleep. Sleep starts when they last used the phone or laptop; short unlocks at night don't count"),
    z
      .object({
        type: z.literal("event"),
        before_min: z.int().min(0).max(720).describe("Minutes before the event starts"),
        not_before: Clock.nullable().default(null).describe("Never earlier than this clock time, or null"),
      })
      .describe("Before the first calendar event of the day. All-day and declined events don't count. A day without events has no alarm"),
    z
      .object({
        type: z.literal("interval"),
        every_min: z.int().min(5).max(1440).describe("Minutes between two reminders"),
        during: z.enum(["always", "phone", "laptop"]).describe("always: by the clock. phone or laptop: counts only minutes of use on that device, and a break of 15 minutes starts the count again"),
        from: Clock.optional().describe("Only from this clock time on. Needs `to`"),
        to: Clock.optional().describe("Only until this clock time. Needs `from`"),
      })
      .describe("Again and again, every so many minutes"),
    z
      .object({
        type: z.literal("window"),
        from: Clock,
        to: Clock.describe("If this isn't later than `from`, it is on the next day"),
      })
      .describe("A quiet period. Goes only with how.type mute"),
  ])
  .describe("When it goes off");

export const How = z
  .discriminatedUnion("type", [
    z
      .object({
        type: z.literal("alarm"),
        snooze_min: z.int().min(1).max(60).default(10),
        stop_after_min: z.int().min(1).max(60).default(10).describe("Stops ringing after this many minutes without an answer"),
      })
      .describe("Rings full screen, also when the phone is silent"),
    z
      .object({
        type: z.literal("notify"),
        message: z.string().max(200).optional().describe("Text of the notification, if the title isn't enough"),
        again_every_min: z.int().min(1).max(240).optional().describe("Repeat every so many minutes until `until` happens, 24 times at most. Needs `until`"),
        until: z.enum(["phone_locked", "dismissed"]).optional().describe("phone_locked: until the owner locks the phone (nothing is shown if it is already locked). dismissed: until they swipe it away. Needs `again_every_min`"),
      })
      .describe("Shows a notification"),
    z.object({ type: z.literal("mute") }).describe("Keeps reminders quiet during a window. Alarms still ring"),
  ])
  .describe("What the phone does");

export const Repeat = z
  .discriminatedUnion("type", [
    z.object({ type: z.literal("once"), date: DateText.describe("YYYY-MM-DD") }).describe("One day only"),
    z.object({ type: z.literal("daily") }),
    z.object({ type: z.literal("weekdays") }).describe("Monday to Friday"),
    z.object({
      type: z.literal("days"),
      days: z
        .array(z.enum(WEEKDAYS))
        .min(1)
        .max(7)
        .refine((days) => new Set(days).size === days.length, "must not name a day twice"),
    }),
    z
      .object({ type: z.literal("monthly"), day: z.union([z.int().min(1).max(31), z.literal("last")]) })
      .describe("One day of every month. 29, 30 and 31 mean the last day in a shorter month"),
  ])
  .describe("The days it goes off. A reminder at 00:30 belongs to the day it goes off on, not to the evening before");

export type When = z.output<typeof When>;
export type How = z.output<typeof How>;
export type Repeat = z.output<typeof Repeat>;

export interface Rule {
  id: string;
  version: number;
  status: "active" | "waiting";
  title: string;
  enabled: boolean;
  when: When | null;
  how: How | null;
  repeat: Repeat;
  skip_date: string | null;
  prompt: string | null;
  created_at: number;
  updated_at: number;
}

export const MAX_RULES = 200;
export const MAX_TITLE = 80;
export const MAX_PROMPT = 1000;

/** Agents like to send null for a field they don't want. */
export const withoutNulls = (value: unknown) =>
  isObject(value) ? Object.fromEntries(Object.entries(value).filter(([, inner]) => inner !== null)) : value;

/** The first thing wrong with some input, as a sentence: "when.at must be …". */
export function firstIssue(error: z.ZodError, root = ""): string {
  let issue = error.issues[0]!;
  let path = [...issue.path];
  while (issue.code === "invalid_union" && issue.errors.length) {
    const best = issue.errors.filter((branch) => branch.length).sort((a, b) => b[0]!.path.length - a[0]!.path.length)[0];
    if (!best) break;
    issue = best[0]! as typeof issue;
    path = [...path, ...issue.path];
  }
  const where = [root, ...path.map(String)].filter(Boolean).join(".") || "input";
  if (issue.code === "invalid_union") {
    const options = "options" in issue && Array.isArray(issue.options) ? `: ${issue.options.join(", ")}` : "";
    return `${where} isn't one of the known kinds${options}`;
  }
  const text = issue.message.replace(/^Invalid input: expected (\S+), received undefined$/, "is missing (expected $1)").replace(/^Invalid input: /, "is wrong: ");
  return `${where} ${text[0]!.toLowerCase()}${text.slice(1)}`;
}

export function parse<T extends z.ZodType>(schema: T, value: unknown, root = ""): z.output<T> {
  const result = schema.safeParse(value);
  if (!result.success) throw new Problem("invalid", `${firstIssue(result.error, root)}.`);
  return result.data;
}

export function checkRepeat(value: unknown): Repeat {
  const repeat = parse(Repeat, withoutNulls(value), "repeat");
  if (repeat.type === "days") return { type: "days", days: WEEKDAYS.filter((day) => repeat.days.includes(day)) };
  return repeat;
}

const minuteOf = (time: string) => Number(time.slice(0, 2)) * 60 + Number(time.slice(3));

/** Checks the three parts together and fills in defaults. Throws a Problem that says how to fix it. */
export function checkParts(parts: { when: unknown; how: unknown; repeat: unknown }): { when: When; how: How; repeat: Repeat } {
  const when = parse(When, withoutNulls(parts.when), "when");
  const how = parse(How, withoutNulls(parts.how), "how");
  const repeat = checkRepeat(parts.repeat);
  const wrong = (message: string) => new Problem("invalid", message);

  if (when.type === "sleep" && when.not_before >= when.not_after) {
    throw wrong(`when.not_before (${when.not_before}) must be earlier than when.not_after (${when.not_after}).`);
  }
  if (when.type === "interval") {
    if ((when.from === undefined) !== (when.to === undefined)) throw wrong("when.from and when.to go together: give both or neither.");
    if (when.from !== undefined && when.from >= when.to!) {
      throw wrong("when.from must be earlier than when.to. For an interval over midnight, make two rules.");
    }
    const length = when.from === undefined ? 1440 : minuteOf(when.to!) - minuteOf(when.from);
    if (when.every_min > length) {
      throw wrong(`when.every_min (${when.every_min}) doesn't fit between ${when.from} and ${when.to}, which is ${length} minutes, so this would never go off.`);
    }
  }
  if (when.type === "window" && how.type !== "mute") throw wrong('A window only goes with how {"type":"mute"}. For a reminder, use when.type time or interval.');
  if (how.type === "mute" && when.type !== "window") throw wrong('Mute only goes with when {"type":"window","from":"23:00","to":"07:00"}.');
  if (how.type === "notify") {
    if ((how.again_every_min === undefined) !== (how.until === undefined)) {
      throw wrong("how.again_every_min and how.until go together: give both or neither.");
    }
    if (how.message !== undefined) {
      how.message = oneLine(how.message, 200);
      if (!how.message) delete how.message;
    }
  }
  return { when, how, repeat };
}

export function checkTitle(value: unknown): string {
  const title = typeof value === "string" ? oneLine(value, 1000) : "";
  if (!title || title.length > MAX_TITLE) throw new Problem("invalid", `title must be 1 to ${MAX_TITLE} characters.`);
  return title;
}

// Plain words

function ordinal(day: number): string {
  if (day >= 11 && day <= 13) return `${day}th`;
  return `${day}${{ 1: "st", 2: "nd", 3: "rd" }[day % 10] ?? "th"}`;
}

function list(words: string[]): string {
  return words.length < 2 ? words.join("") : `${words.slice(0, -1).join(", ")} and ${words.at(-1)}`;
}

/** "every day", "on Mon and Thu", "on the last day of every month" */
export function repeatPhrase(repeat: Repeat): string {
  switch (repeat.type) {
    case "daily":
      return "every day";
    case "weekdays":
      return "on weekdays";
    case "days":
      return `on ${list(repeat.days.map(shortDay))}`;
    case "monthly":
      return repeat.day === "last" ? "on the last day of every month" : `on the ${ordinal(repeat.day)} of every month`;
    case "once":
      return `on ${plainDate(repeat.date)}`;
  }
}

export function explain(rule: Pick<Rule, "status" | "when" | "how" | "repeat">): string {
  const { when, how, repeat } = rule;
  if (rule.status === "waiting" || !when || !how) return "Your agent hasn't read this yet. It won't start by itself.";
  const days = repeatPhrase(repeat);
  if (when.type === "window") return `This keeps reminders quiet from ${when.from} to ${when.to} ${days}. Alarms still ring.`;

  const does = how.type === "alarm" ? "rings" : "sends a notification";
  const somewhatDays = repeat.type === "daily" ? "" : `, ${days}`;
  const again = how.type === "notify" && how.again_every_min ? duration(how.again_every_min) : null;
  const locked = how.type === "notify" && how.until === "phone_locked";
  const until = locked ? "until you lock your phone." : "until you dismiss it.";
  /** Ends the sentence that ends with the days. */
  const end = again ? `, then again every ${again} ${until}${locked ? " Laptop activity doesn't count." : ""}` : ".";
  const repeats = again ? ` It repeats every ${again} ${until}` : "";

  switch (when.type) {
    case "time":
      return repeat.type === "once" ? `This ${does} once, ${days} at ${when.at}${end}` : `This ${does} at ${when.at} ${days}${end}`;
    case "sleep":
      return (
        `This ${does} ${duration(when.after_min)} after you last used your phone or laptop${somewhatDays}. ` +
        `Unlocks under 15 minutes don't count, and it never ${does} before ${when.not_before} or after ${when.not_after}.${repeats}`
      );
    case "event": {
      const floor = when.not_before ? `, but never before ${when.not_before}` : "";
      const wake = how.type === "alarm" ? ", and if your wake alarm is earlier, that one rings instead" : "";
      return `This ${does} ${duration(when.before_min)} before the first event in your calendar${somewhatDays}${floor}. All-day events don't count${wake}.${repeats}`;
    }
    case "interval": {
      const between = when.from ? `, between ${when.from} and ${when.to}` : "";
      const every = duration(when.every_min);
      return when.during === "always"
        ? `This ${does} every ${every} ${days}${between}${end}`
        : `This ${does} after every ${every} on your ${when.during} ${days}${between}${end} A break of 15 minutes starts the count again.`;
    }
  }
}

export function subtitle(rule: Pick<Rule, "status" | "when" | "how" | "repeat">): string {
  const { when, repeat } = rule;
  if (rule.status === "waiting" || !when) return "Waiting for your agent";
  switch (when.type) {
    case "sleep":
      return `${duration(when.after_min)} after sleep starts`;
    case "event":
      return `${duration(when.before_min)} before`;
    case "interval":
      return `Every ${duration(when.every_min)}${when.during === "always" ? "" : ` on my ${when.during}`}`;
    case "window":
      return `${when.from} to ${when.to}`;
    case "time": {
      const days = {
        daily: () => "Every day",
        weekdays: () => "Weekdays",
        days: () => (repeat.type === "days" ? repeat.days.map(shortDay).join(", ") : ""),
        monthly: () => (repeat.type === "monthly" && repeat.day !== "last" ? `On the ${ordinal(repeat.day)}` : "Last day of the month"),
        once: () => (repeat.type === "once" ? plainDate(repeat.date) : ""),
      }[repeat.type]();
      return `${days} at ${when.at}`;
    }
  }
}
