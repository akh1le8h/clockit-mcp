/**
 * Acts as a phone, to try the server by hand:
 *
 *   npm run dev                        in one terminal, with OWNER_PASSWORD in .dev.vars
 *   npm run simulate -- --code 482913  in another, with the code from http://localhost:8787/setup
 *
 * It pairs, connects, reports a made-up day and calendar, follows every rule change, and prints what it hears.
 * Type a line to send it as a prompt for the agent. Ctrl+C ends it. --key uses a phone that is already paired.
 *
 * It doesn't ring. Its next times are rough guesses, not the app's engine.
 */
import { createInterface } from "node:readline";
import { parseArgs } from "node:util";

const { values } = parseArgs({
  options: {
    server: { type: "string", default: "http://localhost:8787" },
    code: { type: "string" },
    key: { type: "string" },
    tz: { type: "string", default: Intl.DateTimeFormat().resolvedOptions().timeZone },
  },
});
const { server, tz } = values;
const MINUTE = 60_000;
const DAY = 86_400_000;

interface Rule {
  id: string;
  version: number;
  status: string;
  title: string;
  enabled: boolean;
  skip_date: string | null;
  when: { type: string; at?: string; not_before?: string | null; not_after?: string; from?: string } | null;
  repeat: { type: string; date?: string };
}

const local = (at: number) => new Date(at).toLocaleString("sv-SE", { timeZone: tz }).replace(" ", "T").slice(0, 16);
const id = (prefix: string) => prefix + crypto.randomUUID().replaceAll("-", "").slice(0, 16);

async function pair(code: string): Promise<string> {
  const response = await fetch(`${server}/api/pair`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ code, name: "Simulated phone", kind: "phone", app: "sim" }),
  });
  const answer = (await response.json()) as { key?: string; message?: string };
  if (!answer.key) throw new Error(answer.message ?? `The server answered ${response.status}`);
  console.log(`Paired. To come back later: npm run simulate -- --key ${answer.key}`);
  return answer.key;
}

/** Today or tomorrow at the rule's clock time. Good enough to see something. */
function guess(rule: Rule) {
  const { id, version, when, enabled } = rule;
  const none = (note: string) => ({ id, version, next_at: null, date: null, note });
  if (rule.status === "waiting" || !when) return none("waiting");
  if (!enabled) return none("off");
  const clock = when.at ?? when.not_after ?? when.from ?? when.not_before;
  if (!clock) return none("needs_use");
  for (let at = Math.ceil(Date.now() / MINUTE) * MINUTE; at < Date.now() + 3 * DAY; at += MINUTE) {
    const [date, time] = local(at).split("T") as [string, string];
    if (time === clock && date !== rule.skip_date && (rule.repeat.date ?? date) === date) return { id, version, next_at: at, date, note: null };
  }
  return none(rule.repeat.type === "once" ? "finished" : "no_events");
}

function madeUpDay(date: string, final: boolean) {
  const start = Date.now() - (final ? DAY : 0) - 3 * 60 * MINUTE;
  const apps = [
    { pkg: "com.google.android.youtube", name: "YouTube", ms: 52 * MINUTE, opens: 6, last_used: start + 60 * MINUTE, hours_ms: Array(24).fill(130_000) },
    { pkg: "com.whatsapp", name: "WhatsApp", ms: 24 * MINUTE, opens: 17, last_used: start + 90 * MINUTE, hours_ms: Array(24).fill(60_000) },
  ];
  return {
    type: "day",
    date,
    data: {
      final, screen_ms: 76 * MINUTE, hours_ms: Array(24).fill(190_000), unlocks: 23, first_unlock: start, last_lock: start + 95 * MINUTE, first_30_min_ms: MINUTE, apps,
      sessions: [{ from: start, to: start + 25 * MINUTE, apps: [{ pkg: "com.whatsapp", ms: 11 * MINUTE }, { pkg: "com.google.android.youtube", ms: 9 * MINUTE }] }],
    },
  };
}

const today = () => local(Date.now()).slice(0, 10);

const calendar = () => ({
  type: "calendar",
  read_at: Date.now(),
  from: today(),
  to: local(Date.now() + 14 * DAY).slice(0, 10),
  events: [{ id: "1", title: "Design review", start: Date.now() + DAY, end: Date.now() + DAY + 60 * MINUTE, all_day: false, declined: false, calendar: "Work" }],
});

const key = values.key ?? (values.code ? await pair(values.code) : undefined);
if (!key) {
  console.error("Give --code from /setup, or --key of a phone that is already paired.");
  process.exit(1);
}

// Node's fetch-style WebSocket takes headers as an option that isn't in the standard.
const Socket = WebSocket as unknown as new (url: string, options: { headers: Record<string, string> }) => WebSocket;
const socket = new Socket(`${server.replace(/^http/, "ws")}/api/ws`, { headers: { authorization: `Bearer ${key}` } });
const send = (message: object) => socket.send(JSON.stringify(message));

socket.addEventListener("open", () => {
  console.log(`Connected, as if in ${tz}. Type a prompt for the agent.`);
  send({ type: "hello", proto: 1, app: "sim", rev: -1, tz, permissions: { notifications: true, full_screen: true, exact_alarms: true, usage: true, calendar: true, battery: false } });
  send(madeUpDay(local(Date.now() - DAY).slice(0, 10), true));
  send(calendar());
  setInterval(() => socket.send("ping"), 30_000);
});

socket.addEventListener("message", ({ data }) => {
  if (data === "pong") return;
  const message = JSON.parse(String(data));
  console.log(`<- ${message.type}`, JSON.stringify({ ...message, type: undefined }));
  if (message.type === "rules") send({ type: "armed", rev: message.rev, sleep_start: null, rules: message.rules.map(guess) });
  if (message.type === "request") send(message.what === "calendar" ? calendar() : madeUpDay(message.date, message.date < today()));
});

socket.addEventListener("error", () => console.error("The connection failed. Is the server running, and the key still valid?"));
socket.addEventListener("close", ({ code, reason }) => {
  console.log(`Closed: ${code} ${reason}`);
  process.exit(code === 1000 ? 0 : 1);
});

createInterface({ input: process.stdin }).on("line", (line) => {
  if (line.trim()) send({ type: "op", op_id: id("o_"), at: Date.now(), op: "rule.create", data: { id: id("r_"), prompt: line.trim(), repeat: { type: "daily" } } });
});
