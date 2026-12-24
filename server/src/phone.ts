import { z } from "zod";
import { laptopMessage } from "./activity.ts";
import { appsMessage, choicesOf, choose } from "./apps.ts";
import { type Device, seen } from "./devices.ts";
import { CalendarReading, DayFacts, saveFacts } from "./facts.ts";
import type { Hub } from "./hub.ts";
import { correct, correctionOfOp, KEEP_DAYS, routineMessage, routinesChanged } from "./routine.ts";
import { checkRepeat, MAX_PROMPT, MAX_TITLE, parse, type Rule } from "./rules.ts";
import { changeSettings, settingsOf } from "./settings.ts";
import { addDays, isDate, isZone } from "./time.ts";
import { clock, cut, DAY, HOUR, isId, isObject, MINUTE, oneLine, Problem } from "./util.ts";

/** Messages from the phone. The socket and POST /api/sync both end up here. */

export const PROTO = 1;

export interface Armed {
  rev: number;
  sleep_start: number | null;
  rules: Record<string, { version: number; next_at: number | null; date: string | null; note: string | null }>;
  at: number;
}

export interface Fired {
  id: string;
  rule_id: string;
  at: number;
  date: string;
  result: string;
  reason: string | null;
}

export type Message = Record<string, unknown> & { type: string };

/** How answers reach the phone that is talking right now. */
export interface Line {
  /** Whether `hello` was already said. */
  hello: boolean;
  send(message: Message): void;
}

/** Handles messages in order. Returns false when the app is too old. */
export function receive(hub: Hub, phone: Device, line: Line, messages: unknown[]): boolean {
  const before = hub.rules.rev;
  const acks: Message[] = [];
  let greeted: Record<string, unknown> | null = null;
  for (const message of messages) {
    if (!isObject(message) || typeof message.type !== "string") {
      line.send({ type: "error", error: "bad_message", message: "A message must be a JSON object with a type." });
      continue;
    }
    if (message.type === "hello") {
      if (typeof message.proto !== "number" || message.proto < PROTO) {
        line.send({ type: "error", error: "app_too_old", message: "This version of the app is too old for the server. Update it." });
        return false;
      }
      hello(hub, phone, line, message);
      greeted = message;
      continue;
    }
    if (!line.hello) {
      line.send({ type: "error", error: "hello_first", message: "Say hello first." });
      continue;
    }
    try {
      handle(hub, message, acks);
    } catch (error) {
      if (!(error instanceof Problem)) throw error;
      line.send({ type: "error", error: error.code, message: error.message });
    }
  }
  // After everything in this batch, so that the phone isn't sent a state from before its own changes.
  if (greeted) snapshot(hub, phone, line, greeted.rev);
  seen(hub, phone);
  if (hub.rules.rev !== before) hub.push(rulesMessage(hub));
  for (const ack of acks) line.send(ack);
  hub.wake();
  return true;
}

export const rulesMessage = (hub: Hub): Message => ({ type: "rules", rev: hub.rules.rev, rules: hub.rules.all() });

function hello(hub: Hub, phone: Device, line: Line, message: Record<string, unknown>): void {
  line.hello = true;
  if (isZone(message.tz) && message.tz !== hub.zone) hub.zone = message.tz;
  if (isObject(message.permissions)) {
    const permissions = Object.entries(message.permissions).filter(([name, on]) => /^[a-z_]{1,30}$/.test(name) && typeof on === "boolean");
    const text = Object.fromEntries(permissions.slice(0, 20));
    if (JSON.stringify(text) !== JSON.stringify(hub.db.get("permissions"))) hub.db.set("permissions", text);
    if (text.calendar === false) hub.db.delete("calendar");
  }
  const app = typeof message.app === "string" ? oneLine(message.app, 20) : null;
  if (app && app !== phone.app) hub.db.run("UPDATE devices SET app = ? WHERE id = ?", app, phone.id);

  line.send({ type: "welcome", proto: PROTO, now: clock.now(), device: { id: phone.id, name: phone.name } });
}

function snapshot(hub: Hub, phone: Device, line: Line, rev: unknown): void {
  if (rev !== hub.rules.rev) line.send(rulesMessage(hub));
  line.send({ type: "settings", settings: settingsOf(hub) });
  line.send(appsMessage(hub));
  line.send(hub.status());
  line.send(laptopMessage(hub));
  // The last answer may not have arrived. So go back further than the 15 minutes between two syncs without a socket.
  const since = phone.last_seen === null ? 0 : phone.last_seen - 20 * MINUTE;
  const choices = choicesOf(hub);
  for (const { date, routine } of routinesChanged(hub, addDays(hub.today, -13), since)) line.send(routineMessage(hub, date, routine, choices));
}

const Instant = z.number().min(0).max(8.64e15).transform(Math.round);
const DateText = z.string().refine(isDate, "must be a date");
const Note = z.string().max(40).nullable().default(null);

const ArmedMessage = z.object({
  rev: z.number(),
  sleep_start: Instant.nullable().default(null),
  rules: z
    .array(z.object({ id: z.string().max(64), version: z.number(), next_at: Instant.nullable().default(null), date: DateText.nullable().default(null), note: Note }))
    .max(400),
});

const FiredMessage = z.object({
  id: z.string().refine(isId, "must be an id"),
  rule_id: z.string().max(64),
  at: Instant,
  date: DateText,
  result: z.enum(["rang", "notified", "dismissed", "snoozed", "missed", "suppressed"]),
  reason: Note,
});

function handle(hub: Hub, message: Record<string, unknown>, acks: Message[]): void {
  /** Does something at most once per id and tells the phone how it went. */
  const once = (opId: string, act: () => void) => {
    const earlier = hub.db.row<{ answer: string }>("SELECT answer FROM ops WHERE id = ?", opId);
    if (earlier) return void acks.push({ type: "ack", op_id: opId, ...(JSON.parse(earlier.answer) as object) });
    let answer: { ok: true } | { ok: false; error: string; message: string } = { ok: true };
    try {
      act();
    } catch (error) {
      if (!(error instanceof Problem)) throw error;
      answer = { ok: false, error: error.code, message: error.message };
    }
    hub.db.run("INSERT INTO ops (id, at, answer) VALUES (?, ?, ?)", opId, clock.now(), JSON.stringify(answer));
    acks.push({ type: "ack", op_id: opId, ...answer });
  };

  switch (message.type) {
    case "op": {
      if (!isId(message.op_id)) throw new Problem("invalid", "An op needs an op_id.");
      once(message.op_id, () => op(hub, message));
      return;
    }
    case "armed": {
      const armed = parse(ArmedMessage, message, "armed");
      const rules = Object.fromEntries(armed.rules.map(({ id, ...rest }) => [id, rest]));
      hub.db.set("armed", { rev: armed.rev, sleep_start: armed.sleep_start, rules, at: clock.now() } satisfies Armed);
      for (const { id, version, note } of armed.rules) {
        const rule = note === "finished" ? hub.rules.find(id) : undefined;
        if (rule?.version === version && rule.repeat.type === "once") hub.rules.change(id, { enabled: false });
      }
      return;
    }
    case "fired": {
      const id = isId(message.id) ? message.id : null;
      if (!id) throw new Problem("invalid", "A fired report needs an id.");
      once(id, () => {
        const { rule_id, at, date, result, reason } = parse(FiredMessage, message, "fired");
        const fired: Fired = { id, rule_id, at, date, result, reason };
        hub.db.run("INSERT OR REPLACE INTO fired (id, at, json) VALUES (?, ?, ?)", id, at, JSON.stringify(fired));
        const rule = hub.rules.find(rule_id);
        const repeats = rule?.how?.type === "notify" && rule.how.again_every_min !== undefined;
        const over = ["dismissed", "missed", "suppressed"].includes(result) || (result === "notified" && !repeats);
        // A report can arrive late. If the rule was changed since, it isn't about this version: the phone says "finished" if that is over too.
        const current = rule !== undefined && rule.updated_at <= at;
        if (over && current && rule.repeat.type === "once" && rule.repeat.date === date) hub.rules.change(rule_id, { enabled: false });
      });
      return;
    }
    case "day": {
      if (!isDate(message.date)) throw new Problem("invalid", "A day needs a date.");
      hub.heard.set(`day:${message.date}`, clock.now());
      acks.push({ type: "ack", op_id: `day:${message.date}`, ...day(hub, message.date, message.data) });
      return;
    }
    case "calendar": {
      const reading = parse(CalendarReading, message, "calendar");
      hub.db.set("calendar", reading);
      hub.heard.set("calendar", clock.now());
      return;
    }
    default:
      // A newer app may know more than we do.
      return;
  }
}

function day(hub: Hub, date: string, data: unknown): object {
  // Too old to keep. Say yes, so that the phone stops sending it.
  if (date < addDays(hub.today, -KEEP_DAYS)) return { ok: true };
  if (date > addDays(hub.today, 1)) return { ok: false, error: "invalid", message: "That day is in the future." };
  try {
    saveFacts(hub, date, parse(DayFacts, data, "data"));
    return { ok: true };
  } catch (error) {
    if (!(error instanceof Problem)) throw error;
    return { ok: false, error: error.code, message: error.message };
  }
}

function op(hub: Hub, message: Record<string, unknown>): void {
  const data = isObject(message.data) ? message.data : {};
  const id = () => {
    if (!isId(data.id)) throw new Problem("invalid", "The rule id is missing or wrong.");
    return data.id;
  };
  switch (message.op) {
    case "rule.create": {
      const prompt = typeof data.prompt === "string" ? data.prompt.trim() : "";
      if (!prompt || prompt.length > MAX_PROMPT) throw new Problem("invalid", `A prompt must be 1 to ${MAX_PROMPT} characters.`);
      const title = cut(oneLine(prompt, MAX_PROMPT), MAX_TITLE) || "New rule";
      hub.rules.add({ id: id(), status: "waiting", title, enabled: true, when: null, how: null, repeat: checkRepeat(data.repeat ?? { type: "daily" }), prompt });
      return;
    }
    case "rule.enable":
      if (typeof data.enabled !== "boolean") throw new Problem("invalid", "enabled must be true or false.");
      hub.rules.change(id(), { enabled: data.enabled });
      return;
    case "rule.repeat":
      hub.rules.change(id(), { repeat: checkRepeat(data.repeat) });
      return;
    case "rule.skip": {
      const date = data.skip_date ?? null;
      if (date !== null && !isDate(date)) throw new Problem("invalid", "skip_date must be a date or null.");
      // The phone forgets a skip once its day is over. If it was offline then, this may arrive after a newer skip, which stays.
      // It is refused, so that the phone drops it and follows the rules as they are here.
      if (date === null && typeof message.at === "number" && message.at < (hub.rules.skippedAt(id()) ?? 0)) {
        throw new Problem("outdated", "Another day has been skipped since.");
      }
      hub.rules.change(id(), { skip_date: date });
      return;
    }
    case "rule.delete":
      hub.rules.remove(id());
      return;
    case "settings.set": {
      const before = JSON.stringify(settingsOf(hub));
      const settings = changeSettings(hub, data);
      if (JSON.stringify(settings) !== before) hub.push({ type: "settings", settings });
      return;
    }
    case "app.category":
      choose(hub, [{ pkg: data.pkg, name: data.name, category: data.category }]);
      return;
    case "routine.correct":
      if (!isDate(data.date)) throw new Problem("invalid", "A correction needs a date.");
      correct(hub, data.date, correctionOfOp(data), 14 * HOUR);
      return;
    default:
      throw new Problem("unknown_op", "This server doesn't know that op. It may need an update.");
  }
}

export const armedOf = (hub: Hub) => hub.db.get<Armed>("armed");

/** The newest report for each rule, from the last 30 days. */
export function lastFired(hub: Hub): Map<string, Fired> {
  const rows = hub.db.rows<{ json: string }>("SELECT json FROM fired WHERE at > ? ORDER BY at", clock.now() - 30 * DAY);
  return new Map(rows.map((row) => JSON.parse(row.json) as Fired).map((fired) => [fired.rule_id, fired]));
}

export function firedBetween(hub: Hub, from: number, to: number): Fired[] {
  return hub.db.rows<{ json: string }>("SELECT json FROM fired WHERE at >= ? AND at < ? ORDER BY at", from, to).map((row) => JSON.parse(row.json) as Fired);
}

export const nextOf = (hub: Hub, rule: Rule) => {
  const armed = armedOf(hub)?.rules[rule.id];
  return armed && armed.version === rule.version ? armed : null;
};
