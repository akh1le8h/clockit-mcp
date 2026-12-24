import { evictDurableObject, runDurableObjectAlarm } from "cloudflare:test";
import { env } from "cloudflare:workers";
import { describe, expect, it } from "vitest";
import {
  addLaptop, agent, armed, at, connect, DAY, freshServer, get, hello, HOUR, inHub, MINUTE, type Msg, NOW, pairPhone, post, session, sleep, sync, travel, travelTo, until, use,
} from "./helpers.ts";

freshServer();

let ops = 0;
const op = (name: string, data: object, op_id = `o_${++ops}`) => ({ type: "op", op_id, at: NOW, op: name, data });
const types = (messages: Msg[]) => messages.map((message) => message.type);
const last = (messages: Msg[], type: string) => messages.filter((message) => message.type === type).at(-1)!;
const PROMPT = "Wake me an hour before my first event, but never before 6";
const day = (more: object = {}) => ({ final: true, screen_ms: 3_600_000, unlocks: 12, first_unlock: at("2026-12-13T07:00"), last_lock: at("2026-12-13T23:12"), first_30_min_ms: 60_000, ...more });

/** Sends messages over a socket or over HTTP. Both have to behave the same. */
async function overSocket(key: string, messages: unknown[]): Promise<Msg[]> {
  const phone = await connect(key);
  for (const message of [hello(), ...messages]) phone.send(message);
  phone.send("ping");
  await phone.next("pong");
  await sleep(20);
  phone.socket.close(1000);
  return phone.heard.filter((message) => message.type !== "pong");
}

describe.each([
  ["socket", overSocket],
  ["/api/sync", (key: string, messages: unknown[]) => sync(key, messages)],
])("messages over %s", (_, send) => {
  it("answers hello with everything the phone needs", async () => {
    const { id, key } = await pairPhone();
    const messages = await send(key, []);
    expect(types(messages)).toEqual(["welcome", "settings", "apps", "status", "laptop"]);
    expect(messages[0]).toEqual({ type: "welcome", proto: 1, now: NOW, device: { id, name: "Pixel 9" } });
    expect(messages[1]).toEqual({ type: "settings", settings: { calendar_check: "22:00", daily_summary: true, sync_problems: true, weekly_report: false } });
    expect(messages[2]).toEqual({ type: "apps", categories: {} });
    expect(messages[3]).toEqual({ type: "status", agent: { connected: false, name: null, last_seen: null }, laptops: [] });
    expect(messages[4]).toEqual({ type: "laptop", intervals: [] });
  });

  it("creates, changes and deletes rules, and sends the list before the acks", async () => {
    const { key } = await pairPhone();
    const create = op("rule.create", { id: "r_1", prompt: PROMPT, repeat: { type: "days", days: ["fri", "mon"] } });
    let messages = await send(key, [create]);
    expect(types(messages).at(-1)).toBe("ack");
    expect(types(messages).indexOf("rules")).toBeLessThan(types(messages).indexOf("ack"));
    expect(last(messages, "ack")).toEqual({ type: "ack", op_id: create.op_id, ok: true });
    expect(last(messages, "rules")).toEqual({
      type: "rules",
      rev: 1,
      rules: [{ id: "r_1", version: 1, status: "waiting", title: PROMPT, enabled: true, when: null, how: null, repeat: { type: "days", days: ["mon", "fri"] }, skip_date: null, prompt: PROMPT, created_at: NOW, updated_at: NOW }],
    });
    messages = await send(key, [op("rule.enable", { id: "r_1", enabled: false }), op("rule.skip", { id: "r_1", skip_date: "2026-12-18" })]);
    expect(last(messages, "rules")).toMatchObject({ rev: 3, rules: [{ version: 3, enabled: false, skip_date: "2026-12-18" }] });
    messages = await send(key, [op("rule.repeat", { id: "r_1", repeat: { type: "daily" } })]);
    expect(last(messages, "rules").rules[0]).toMatchObject({ repeat: { type: "daily" }, skip_date: null });
    messages = await send(key, [op("rule.delete", { id: "r_1" })]);
    expect(last(messages, "rules")).toEqual({ type: "rules", rev: 5, rules: [] });
    messages = await send(key, [op("rule.enable", { id: "r_1", enabled: true }), op("rule.delete", { id: "r_1" })]);
    expect(messages.filter((message) => message.type === "ack")).toEqual([
      expect.objectContaining({ ok: false, error: "gone" }),
      expect.objectContaining({ ok: false, error: "gone" }),
    ]);
  });

  it("keeps what apps count as, and tells the phone after hello and on a change", async () => {
    const { key } = await pairPhone();
    const say = (pkg: unknown, category: unknown, id?: string) => op("app.category", { pkg, name: "App", category }, id);
    expect(last(await send(key, []), "apps")).toEqual({ type: "apps", categories: {} });
    const messages = await send(key, [say("com.yt", "wasted"), say("com.wa", "personal"), say("com.doc", "productive")]);
    expect(last(messages, "apps").categories).toEqual({ "com.yt": "wasted", "com.wa": "personal", "com.doc": "productive" });
    expect(types(messages).slice(-1)).toEqual(["ack"]);
    expect(last(await send(key, [say("com.wa", "depends"), say("com.yt", "personal")]), "apps").categories).toEqual({ "com.yt": "personal", "com.doc": "productive" });
    for (const bad of [say("other", "wasted"), say("", "wasted"), say(7, "wasted"), say("com.x", "fun"), say("x".repeat(201), "wasted")]) {
      expect((await send(key, [bad])).at(-1)).toMatchObject({ type: "ack", ok: false, error: "invalid" });
    }
    await inHub((hub) => {
      for (let turn = 0; turn < 498; turn++) hub.db.run("INSERT INTO apps VALUES (?, 'x', 'wasted')", `com.x${turn}`);
    });
    expect((await send(key, [say("com.more", "wasted")])).at(-1)).toMatchObject({ ok: false, error: "too_many" });
    expect((await send(key, [say("com.yt", "wasted")])).at(-1)).toMatchObject({ ok: true });
    // A strange name is only a name.
    await send(key, [say("com.yt", "depends"), say("__proto__", "wasted")]);
    await inHub(async (hub) => expect(JSON.stringify((await import("../src/apps.ts")).appsMessage(hub))).toContain('"__proto__":"wasted"'));
  });

  it("does an op once, however often it is sent", async () => {
    const { key } = await pairPhone();
    const create = op("rule.create", { id: "r_1", prompt: PROMPT, repeat: { type: "daily" } });
    await send(key, [create, create]);
    await send(key, [op("rule.delete", { id: "r_1" })]);
    const messages = await send(key, [create]);
    expect(last(messages, "ack").ok).toBe(true);
    await inHub((hub) => expect(hub.rules.all()).toEqual([]));
  });

  it("refuses bad ops and goes on", async () => {
    const { key } = await pairPhone();
    const messages = await send(key, [
      op("rule.create", { id: "r_1", prompt: "", repeat: { type: "daily" } }),
      op("rule.create", { id: "bad id!", prompt: "x", repeat: { type: "daily" } }),
      op("rule.create", { id: "r_1", prompt: "x".repeat(1001), repeat: { type: "daily" } }),
      op("rule.create", { id: "r_1", prompt: "x", repeat: { type: "days", days: [] } }),
      op("settings.set", { calendar_check: "25:00" }),
      op("rule.explode", {}),
      { type: "op", op: "rule.delete", data: {} },
      { type: "from_the_future", x: 1 },
      op("rule.create", { id: "r_1", prompt: "Fine", repeat: { type: "daily" } }),
    ]);
    const acks = messages.filter((message) => message.type === "ack");
    expect(acks.map((ack) => ack.ok)).toEqual([false, false, false, false, false, false, true]);
    expect(acks.slice(0, 6).every((ack) => ack.error && ack.message)).toBe(true);
    expect(acks[5]!.error).toBe("unknown_op");
    expect(types(messages).filter((type) => type === "error")).toHaveLength(1);
  });

  it("cuts a long prompt for the title and keeps the prompt", async () => {
    const { key } = await pairPhone();
    const prompt = `Wake me\n${"very ".repeat(100)}early`;
    const rule = last(await send(key, [op("rule.create", { id: "r_1", prompt, repeat: { type: "daily" } })]), "rules").rules[0];
    expect(rule.prompt).toBe(prompt);
    expect(rule.title.length).toBeLessThanOrEqual(80);
    expect(rule.title).toMatch(/^Wake me very very .*…$/);
  });

  it("changes settings", async () => {
    const { key } = await pairPhone();
    const messages = await send(key, [op("settings.set", { calendar_check: null, weekly_report: true })]);
    expect(last(messages, "settings").settings).toEqual({ calendar_check: null, daily_summary: true, sync_problems: true, weekly_report: true });
  });

  it("acknowledges days and fired reports", async () => {
    const { key } = await pairPhone();
    const messages = await send(key, [
      { type: "day", date: "2026-12-13", data: day() },
      { type: "day", date: "2020-01-01", data: day() },
      { type: "day", date: "2026-12-12", data: { screen_ms: "a lot" } },
      { type: "fired", id: "f_1", rule_id: "r_gone", at: NOW, date: "2026-12-14", result: "rang", reason: null },
    ]);
    expect(messages.filter((message) => message.type === "ack")).toEqual([
      { type: "ack", op_id: "day:2026-12-13", ok: true },
      { type: "ack", op_id: "day:2020-01-01", ok: true },
      { type: "ack", op_id: "day:2026-12-12", ok: false, error: "invalid", message: expect.any(String) },
      { type: "ack", op_id: "f_1", ok: true },
    ]);
    await inHub((hub) => expect(hub.db.rows("SELECT date FROM days")).toEqual([{ date: "2026-12-13" }]));
  });

  it("turns a one-time rule off once it is over", async () => {
    const { key } = await pairPhone();
    const { access_token } = await agent();
    const once = async (title: string) =>
      (await use(access_token, "create_rule", { title, when: { type: "time", at: "18:00" }, how: { type: "alarm" }, repeat: { type: "once", date: "2026-12-14" } })).data.rule.id as string;
    const [ringing, dismissed, finished] = [await once("A"), await once("B"), await once("C")];
    const fired = (id: string, rule_id: string, result: string) => ({ type: "fired", id, rule_id, at: NOW, date: "2026-12-14", result, reason: null });
    await send(key, [
      fired("f_1", ringing, "rang"),
      fired("f_2", dismissed, "dismissed"),
      { type: "armed", rev: 3, sleep_start: null, rules: [{ id: finished, version: 1, next_at: null, date: null, note: "finished" }] },
    ]);
    await inHub((hub) => expect(hub.rules.all().map((rule) => [rule.title, rule.enabled])).toEqual(expect.arrayContaining([["A", true], ["B", false], ["C", false]])));
  });

  it("leaves a one-time rule on that was moved after it rang, when the report arrives late", async () => {
    const { key } = await pairPhone();
    await sync(key, []);
    const { access_token } = await agent();
    const once = { title: "A", how: { type: "alarm" }, repeat: { type: "once", date: "2026-12-14" } };
    const { id } = (await use(access_token, "create_rule", { ...once, when: { type: "time", at: "10:10" } })).data.rule;
    travel(30 * MINUTE);
    await use(access_token, "update_rule", { id, when: { type: "time", at: "18:00" } });
    await sync(key, [{ type: "fired", id: "f_1", rule_id: id, at: NOW + 11 * MINUTE, date: "2026-12-14", result: "dismissed", reason: null }]);
    await inHub((hub) => expect(hub.rules.find(id)).toMatchObject({ enabled: true, version: 2 }));
    await sync(key, [{ type: "fired", id: "f_2", rule_id: id, at: at("2026-12-14T18:01"), date: "2026-12-14", result: "dismissed", reason: null }]);
    await inHub((hub) => expect(hub.rules.find(id)!.enabled).toBe(false));
  });

  it("keeps a newer skip when the phone forgets the last one late", async () => {
    const { key } = await pairPhone();
    await sync(key, [op("rule.create", { id: "r_1", prompt: "x", repeat: { type: "daily" } }), op("rule.skip", { id: "r_1", skip_date: "2026-12-14" })]);
    travel(DAY);
    const forgotten = { ...op("rule.skip", { id: "r_1", skip_date: null }, "o_forget"), at: NOW + DAY - HOUR };
    await inHub((hub) => void hub.rules.change("r_1", { skip_date: "2026-12-15" }));
    expect(await sync(key, [forgotten])).toContainEqual(expect.objectContaining({ type: "ack", op_id: "o_forget", ok: false, error: "outdated" }));
    await inHub((hub) => expect(hub.rules.find("r_1")!.skip_date).toBe("2026-12-15"));
    // The owner can still take it back.
    await sync(key, [{ ...op("rule.skip", { id: "r_1", skip_date: null }, "o_back"), at: NOW + DAY + MINUTE }]);
    await inHub((hub) => expect([hub.rules.find("r_1")!.skip_date, hub.rules.skippedAt("r_1")]).toEqual([null, null]));
  });
});

describe("hello", () => {
  it("comes first", async () => {
    const { key } = await pairPhone();
    const messages = await sync(key, [op("rule.create", { id: "r_1", prompt: "x", repeat: { type: "daily" } })], null);
    expect(messages).toEqual([expect.objectContaining({ type: "error", error: "hello_first" })]);
    await inHub((hub) => expect(hub.rules.all()).toEqual([]));
  });

  it("brings the rules only when the phone has another rev", async () => {
    const { key } = await pairPhone();
    await sync(key, [op("rule.create", { id: "r_1", prompt: "x", repeat: { type: "daily" } })]);
    expect(types(await sync(key, []))).toEqual(["welcome", "rules", "settings", "apps", "status", "laptop"]);
    expect(types(await sync(key, [], hello({ rev: 1 })))).toEqual(["welcome", "settings", "apps", "status", "laptop"]);
    expect(types(await sync(key, [], hello({ rev: 7 })))).toContain("rules");
  });

  it("sets the time zone, unless it is nonsense", async () => {
    const { key } = await pairPhone();
    await sync(key, []);
    await sync(key, [], hello({ tz: "Mars/Olympus" }));
    await inHub((hub) => expect(hub.zone).toBe("Asia/Kolkata"));
    await sync(key, [], hello({ tz: "Europe/Berlin" }));
    await inHub((hub) => expect(hub.zone).toBe("Europe/Berlin"));
  });

  it("brings routines that changed since last time", async () => {
    const { key } = await pairPhone();
    await sync(key, []);
    travel(HOUR);
    const { access_token } = await agent();
    await use(access_token, "save_routine", { date: "2026-12-13", blocks: [{ from: "13:00", to: "14:00", title: "Lunch", kind: "meal", split: { personal: 60 } }] });
    travel(HOUR);
    const first = await sync(key, []);
    expect(last(first, "routine")).toMatchObject({ date: "2026-12-13", routine: { totals: { productive: 0, personal: 60, wasted: 0 } } });
    travel(HOUR);
    expect(types(await sync(key, []))).not.toContain("routine");
  });

  it("fills the totals of a routine for older apps, from the app choices", async () => {
    const { key } = await pairPhone();
    const [from, to] = [at("2026-12-13T07:00"), at("2026-12-13T07:24")];
    const day = { apps: [{ pkg: "yt", name: "YouTube", ms: 9 * MINUTE }, { pkg: "chrome", name: "Chrome", ms: 4 * MINUTE }], sessions: [{ from, to, apps: [{ pkg: "yt", ms: 9 * MINUTE }, { pkg: "chrome", ms: 4 * MINUTE }] }] };
    await sync(key, [{ type: "day", date: "2026-12-13", data: day }, op("app.category", { pkg: "yt", name: "YouTube", category: "wasted" })]);
    const { access_token } = await agent();
    await use(access_token, "save_routine", { date: "2026-12-13", blocks: [{ from: "07:00", to: "07:24", title: "Morning", kind: "phone", split: { personal: 4 } }] });
    const { routine } = last(await sync(key, []), "routine");
    expect(routine.totals).toEqual({ productive: 0, personal: 4, wasted: 9 });
    expect(routine.blocks[0].split).toEqual({ productive: 0, personal: 4, wasted: 0 });
  });

  it("brings a routine again when the answer that had it was lost", async () => {
    const { key } = await pairPhone();
    await sync(key, []);
    travel(5 * MINUTE);
    const { access_token } = await agent();
    await use(access_token, "save_routine", { date: "2026-12-13", blocks: [{ from: "13:00", to: "14:00", title: "Lunch", kind: "meal" }] });
    travel(10 * MINUTE);
    await sync(key, []); // never arrives
    travel(15 * MINUTE);
    expect(types(await sync(key, []))).toContain("routine");
  });

  it("brings a routine that was sent into a dead connection", async () => {
    const { key } = await pairPhone();
    const phone = await connect(key);
    phone.send(hello());
    await phone.next("laptop");
    travel(HOUR);
    const { access_token } = await agent();
    await use(access_token, "save_routine", { date: "2026-12-13", blocks: [{ from: "13:00", to: "14:00", title: "Lunch", kind: "meal" }] });
    // Only now does anyone notice that the connection is gone.
    travel(40 * MINUTE);
    phone.socket.close(1000);
    await until(() => phone.closed !== null);
    travel(MINUTE);
    expect(types(await sync(key, []))).toContain("routine");
  });

  it("closes with 4426 when the app is too old", async () => {
    const { key } = await pairPhone();
    const phone = await connect(key);
    phone.send(hello({ proto: 0 }));
    await until(() => phone.closed !== null);
    expect(phone.closed!.code).toBe(4426);
    expect((await post("/api/sync", { messages: [hello({ proto: 0 })] }, { authorization: `Bearer ${key}` })).status).toBe(426);
  });
});

describe("the socket", () => {
  it("needs a key and an upgrade", async () => {
    const { key } = await pairPhone();
    expect((await get("/api/ws", { upgrade: "websocket" })).status).toBe(401);
    expect((await get("/api/ws", { authorization: `Bearer ${key.slice(0, -1)}${key.endsWith("A") ? "B" : "A"}`, upgrade: "websocket" })).status).toBe(401);
    expect((await get(`/api/ws?key=${key}`, { upgrade: "websocket" })).status).toBe(401);
    expect((await get("/api/ws", { authorization: `Bearer ${key}` })).status).toBe(426);
  });

  it("replaces an older connection with 4408", async () => {
    const { key } = await pairPhone();
    const old = await connect(key);
    const next = await connect(key);
    await until(() => old.closed !== null);
    expect(old.closed!.code).toBe(4408);
    next.send(hello());
    await next.next("welcome");
    expect(next.closed).toBe(null);
  });

  it("answers ping, survives nonsense, and hangs up on huge messages", async () => {
    const { key } = await pairPhone();
    const phone = await connect(key);
    phone.send("ping");
    await phone.next("pong");
    phone.send("{");
    expect((await phone.next("error")).error).toBe("bad_json");
    phone.send("[1]");
    expect((await phone.next("error")).error).toBe("bad_message");
    phone.send(hello());
    await phone.next("welcome");
    phone.send("x".repeat(1_000_001));
    await until(() => phone.closed !== null);
    expect(phone.closed!.code).toBe(1009);
  });

  it("goes on after the object slept", async () => {
    const { key } = await pairPhone();
    const phone = await connect(key);
    phone.send(hello());
    await phone.next("laptop");
    await evictDurableObject(env.HUB.getByName("owner"));
    await inHub((hub) => expect(hub.phoneOnline).toBe(true));
    phone.send(op("rule.create", { id: "r_1", prompt: "x", repeat: { type: "daily" } }));
    expect((await phone.next("rules")).rules).toHaveLength(1);
    expect((await phone.next("ack")).ok).toBe(true);
  });

  it("gets the new state before the ack, because the ack ends its own copy of the change", async () => {
    const { key } = await pairPhone();
    const phone = await connect(key);
    phone.send(hello());
    await phone.next("laptop");
    const before = phone.heard.length;
    phone.send(op("rule.create", { id: "r_1", prompt: "x", repeat: { type: "daily" } }));
    await phone.next("ack");
    phone.send(op("settings.set", { weekly_report: true }));
    await phone.next("ack");
    expect(types(phone.heard.slice(before))).toEqual(["rules", "ack", "settings", "ack"]);
  });

  it("hears at once what others change", async () => {
    const { key } = await pairPhone();
    const phone = await connect(key);
    phone.send(hello());
    await phone.next("laptop");
    const { access_token, client } = await agent("Helper");
    expect((await phone.next("status")).agent.connected).toBe(false);
    expect((await phone.next("status")).agent).toEqual({ connected: true, name: "Helper", last_seen: NOW });
    await phone.next("settings");
    await use(access_token, "update_settings", { weekly_report: true });
    expect((await phone.next("settings")).settings.weekly_report).toBe(true);
    await sync(key, [op("rule.create", { id: "r_1", prompt: "From the other connection", repeat: { type: "daily" } })]);
    expect((await phone.next("rules")).rules[0].id).toBe("r_1");
    await inHub(async (hub) => (await import("../src/auth/tokens.ts")).signOutClient(hub, client));
    expect((await phone.next("status")).agent.connected).toBe(false);
  });
});

describe("laptop activity", () => {
  const beat = async (key: string, body: object) => {
    const response = await post("/api/activity", body, { authorization: `Bearer ${key}` });
    expect(response.status).toBe(200);
  };
  const spans = () => inHub(async (hub) => (await import("../src/activity.ts")).laptopSpans(hub));
  const total = (date = "2026-12-14") => inHub((hub) => hub.db.row<{ ms: number }>("SELECT ms FROM laptop_days WHERE date = ?", date)?.ms ?? 0);

  it("joins beats less than 3 minutes apart", async () => {
    const key = await addLaptop();
    for (let turn = 0; turn < 5; turn++) {
      await beat(key, { at: NOW + turn * MINUTE, idle_s: 0 });
      travel(MINUTE);
    }
    travel(3 * MINUTE);
    await beat(key, { at: NOW + 8 * MINUTE, idle_s: 60 });
    expect(await spans()).toEqual([[NOW, NOW + 4 * MINUTE], [NOW + 7 * MINUTE, NOW + 7 * MINUTE]]);
  });

  it("counts since only when it is given, up to 12 hours", async () => {
    const key = await addLaptop();
    await beat(key, { at: NOW, idle_s: 0, since: NOW - 40 * MINUTE });
    expect(await spans()).toEqual([[NOW - 40 * MINUTE, NOW]]);
    travel(20 * HOUR);
    await beat(key, { at: NOW + 20 * HOUR, idle_s: 0, since: NOW + HOUR });
    expect((await spans())[1]).toEqual([NOW + 8 * HOUR, NOW + 20 * HOUR]);
  });

  it("trusts its own clock", async () => {
    const key = await addLaptop();
    await beat(key, { at: NOW - DAY, idle_s: 30, since: NOW - DAY - 10 * MINUTE });
    expect(await spans()).toEqual([[NOW - 10 * MINUTE, NOW - 30_000]]);
    // Up to two minutes off is fine.
    travel(5 * MINUTE);
    await beat(key, { at: NOW + 4 * MINUTE, idle_s: 0 });
    expect((await spans()).at(-1)).toEqual([NOW + 4 * MINUTE, NOW + 4 * MINUTE]);
  });

  it("takes a stretch that arrives while the laptop is idle", async () => {
    const key = await addLaptop();
    travel(3 * HOUR);
    await beat(key, { at: NOW + 3 * HOUR, idle_s: 2 * 3600, since: NOW });
    expect(await spans()).toEqual([[NOW, NOW + HOUR]]);
  });

  it("merges several laptops and counts overlapping use once", async () => {
    const cookie = await session();
    const [one, two] = [await addLaptop(cookie, "One"), await addLaptop(cookie, "Two")];
    await beat(one, { at: NOW, idle_s: 0, since: NOW - 60 * MINUTE });
    await beat(two, { at: NOW, idle_s: 0, since: NOW - 90 * MINUTE });
    expect(await spans()).toEqual([[NOW - 90 * MINUTE, NOW]]);
    expect(await total()).toBe(90 * MINUTE);
  });

  it("splits the daily total at local midnight", async () => {
    const { key: phone } = await pairPhone();
    await sync(phone, []);
    const key = await addLaptop();
    travelTo(at("2026-12-15T00:20"));
    await beat(key, { at: at("2026-12-15T00:20"), idle_s: 0, since: at("2026-12-14T23:30") });
    expect([await total("2026-12-14"), await total("2026-12-15")]).toEqual([30 * MINUTE, 20 * MINUTE]);
  });

  it("puts a hundred late beats in the right places and tells the phone once", async () => {
    const { key: phoneKey } = await pairPhone();
    const phone = await connect(phoneKey);
    phone.send(hello());
    await phone.next("laptop");
    const key = await addLaptop();
    // One stretch the server already has, in the middle of the others.
    await beat(key, { at: NOW, idle_s: 24.25 * 3600, since: NOW - 24.5 * HOUR });
    await sleep(1700);
    const told = () => phone.heard.filter((message) => message.type === "laptop").length;
    const before = told();
    const stretches = Array.from({ length: 100 }, (_, index) => {
      const from = NOW - 47 * HOUR + index * 28 * MINUTE;
      return [from, from + 10 * MINUTE] as const;
    });
    for (const [since, to] of stretches) await beat(key, { at: NOW, idle_s: (NOW - to) / 1000, since });
    await sleep(1700);
    expect(told() - before).toBe(1);

    const { merge } = await import("../src/activity.ts");
    const expected = merge([...stretches.map(([from, to]): [number, number] => [from, to]), [NOW - 24.5 * HOUR, NOW - 24.25 * HOUR]], 3 * MINUTE);
    expect(expected.length).toBeGreaterThan(90);
    expect(await spans()).toEqual(expected);
    expect(phone.heard.filter((message) => message.type === "laptop").at(-1)!.intervals).toEqual(expected);
    const days = await inHub((hub) => hub.db.rows<{ ms: number }>("SELECT ms FROM laptop_days"));
    expect(days.reduce((sum, { ms }) => sum + ms, 0)).toBe(expected.reduce((sum, [from, to]) => sum + to - from, 0));
  });

  it("tells the phone when an interval begins, then every 5 minutes at most", async () => {
    const { key: phoneKey } = await pairPhone();
    const phone = await connect(phoneKey);
    phone.send(hello());
    await phone.next("laptop");
    const key = await addLaptop();
    const told = () => phone.heard.filter((message) => message.type === "laptop").length;
    await beat(key, { at: NOW, idle_s: 0 });
    await until(() => told() === 2);
    // As the script does: while it is in use, every beat goes on where the last one ended.
    for (let turn = 1; turn <= 5; turn++) {
      travel(MINUTE);
      await beat(key, { at: NOW + turn * MINUTE, idle_s: 0, since: NOW + (turn - 1) * MINUTE });
      if (turn === 1) await sleep(1700);
      if (turn < 5) expect(told()).toBe(2);
    }
    await until(() => told() === 3);
    expect(phone.heard.at(-2)).toMatchObject({ type: "laptop", intervals: [[NOW, NOW + 5 * MINUTE]] });
    // The server collects beats for a second and a half before it tells the phone, three times here.
  }, 15_000);

  it("refuses nonsense", async () => {
    const key = await addLaptop();
    for (const body of [{}, { at: "now", idle_s: 0 }, { at: NOW, idle_s: -1 }]) {
      expect((await post("/api/activity", body, { authorization: `Bearer ${key}` })).status).toBe(400);
    }
  });
});

describe("retention", () => {
  it("cleans up once a day, by the periods in PROTOCOL.md", async () => {
    const { key } = await pairPhone();
    await sync(key, [
      { type: "day", date: "2026-12-14", data: day() },
      { type: "day", date: "2026-12-13", data: day() },
      op("rule.create", { id: "r_1", prompt: "x", repeat: { type: "daily" } }, "o_old"),
      { type: "fired", id: "f_old", rule_id: "r_1", at: NOW, date: "2026-12-14", result: "rang", reason: null },
    ]);
    const laptop = await addLaptop();
    await post("/api/activity", { at: NOW, idle_s: 0, since: NOW - HOUR }, { authorization: `Bearer ${laptop}` });
    const { access_token } = await agent();
    await use(access_token, "correct_routine", { date: "2026-12-14", from: "08:00", to: "09:00", title: "Run", category: "personal" });
    const count = () =>
      inHub((hub) => Object.fromEntries(["days", "routines", "laptop_days", "laptop_use", "ops", "fired", "tokens", "clients", "sessions", "rules"].map((table) => [table, hub.db.row<{ n: number }>(`SELECT COUNT(*) AS n FROM ${table}`)!.n])));
    const run = async (after: number) => {
      travelTo(NOW + after);
      // The test's days lie in the past, so the runtime may set off the alarm itself. Out of its reach, only the test does.
      await inHub((_, state) => state.storage.setAlarm(Date.now() + 3650 * DAY));
      expect(await runDurableObjectAlarm(env.HUB.getByName("owner"))).toBe(true);
      return count();
    };
    expect(await run(DAY)).toMatchObject({ days: 2, laptop_use: 1, ops: 2, fired: 1, sessions: 0 });
    expect(await run(3 * DAY)).toMatchObject({ laptop_use: 0, laptop_days: 1, ops: 2 });
    expect(await run(15 * DAY)).toMatchObject({ ops: 0, fired: 1 });
    expect(await run(31 * DAY)).toMatchObject({ fired: 0, tokens: 2 });
    expect(await run(61 * DAY)).toMatchObject({ tokens: 0, clients: 1 });
    expect(await run(365 * DAY)).toMatchObject({ days: 1, routines: 1, laptop_days: 1 });
    expect(await run(366 * DAY)).toMatchObject({ days: 0, routines: 0, laptop_days: 0, rules: 1 });
    // The next one is a day away, not sooner.
    await inHub(async (_, state) => expect(await state.storage.getAlarm()).toBe(NOW + 367 * DAY));
  });
});

it("remembers what the phone armed", async () => {
  const { key } = await pairPhone();
  await sync(key, [op("rule.create", { id: "r_1", prompt: "x", repeat: { type: "daily" } }), armed({ type: "rules", rev: 1, rules: [{ id: "r_1", version: 1 }] })]);
  await inHub((hub) => expect(hub.db.get("armed")).toMatchObject({ rev: 1, rules: { r_1: { version: 1, date: "2026-12-15" } } }));
});
