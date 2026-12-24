import { reset, runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, expect } from "vitest";
import type { Hub } from "../src/hub.ts";
import { clock, sha256 } from "../src/util.ts";

export const ORIGIN = "https://clockit.example";
export const PASSWORD = env.OWNER_PASSWORD;
export const REDIRECT = "https://agent.example/callback";
export const VERIFIER = "a-verifier-for-tests-that-is-long-enough-for-pkce";
export const ZONE = "Asia/Kolkata";
export const MINUTE = 60_000;
export const HOUR = 60 * MINUTE;
export const DAY = 24 * HOUR;

/** Monday 14 Dec 2026, 10:00 in Kolkata. */
export const NOW = Date.parse("2026-12-14T10:00:00+05:30");
export const at = (local: string) => Date.parse(`${local}:00+05:30`);

let now = NOW;
export const travel = (ms: number) => (now += ms);
export const travelTo = (instant: number) => (now = instant);

export function freshServer(): void {
  beforeEach(async () => {
    await reset();
    now = NOW;
    clock.now = () => now;
  });
  afterEach(() => {
    clock.now = () => Date.now();
  });
}

export const inHub = <T>(act: (hub: Hub, state: DurableObjectState) => T | Promise<T>): Promise<T> =>
  runInDurableObject(env.HUB.getByName("owner"), act as never) as Promise<T>;

export const get = (path: string, headers: Record<string, string> = {}) =>
  exports.default.fetch(new Request(ORIGIN + path, { headers, redirect: "manual" }));

export const post = (path: string, body: unknown, headers: Record<string, string> = {}) =>
  exports.default.fetch(
    new Request(ORIGIN + path, { method: "POST", redirect: "manual", body: typeof body === "string" ? body : JSON.stringify(body), headers: { "content-type": "application/json", ...headers } }),
  );

export const postForm = (path: string, fields: Record<string, string>, headers: Record<string, string> = {}) =>
  exports.default.fetch(
    new Request(ORIGIN + path, {
      method: "POST",
      redirect: "manual",
      body: new URLSearchParams(fields).toString(),
      headers: { "content-type": "application/x-www-form-urlencoded", ...headers },
    }),
  );

/** Sends all but the last byte. The function it returns sends that one and gives the answer. */
export async function slowPost(path: string, body: string, headers: Record<string, string>): Promise<() => Promise<Response>> {
  const { readable, writable } = new TransformStream<Uint8Array, Uint8Array>();
  const writer = writable.getWriter();
  const bytes = new TextEncoder().encode(body);
  const answer = exports.default.fetch(new Request(ORIGIN + path, { method: "POST", redirect: "manual", body: readable, headers }));
  await writer.write(bytes.slice(0, -1));
  await sleep(100);
  return async () => {
    // Nobody reads the rest when the answer came early.
    void writer.write(bytes.slice(-1)).then(() => writer.close()).catch(() => {});
    return answer;
  };
}

/** The hidden fields of the first form on a page. */
export function hidden(page: string): Record<string, string> {
  const plain = (text: string) => text.replaceAll("&quot;", '"').replaceAll("&lt;", "<").replaceAll("&gt;", ">").replaceAll("&#39;", "'").replaceAll("&amp;", "&");
  const form = /<form[\s\S]*?<\/form>/.exec(page)?.[0] ?? "";
  return Object.fromEntries([...form.matchAll(/<input type="hidden" name="([^"]*)" value="([^"]*)">/g)].map((match) => [match[1]!, plain(match[2]!)]));
}

export const cookieOf = (response: Response) =>
  response.headers
    .getSetCookie()
    .map((line) => line.split(";")[0])
    .join("; ");

// The owner in a browser

export async function signIn(password = PASSWORD, ip = "192.0.2.1"): Promise<Response> {
  const page = await get("/setup");
  return postForm("/setup/sign-in", { ...hidden(await page.text()), password }, { cookie: cookieOf(page), origin: ORIGIN, "cf-connecting-ip": ip });
}

export async function session(): Promise<string> {
  const response = await signIn();
  expect(response.status).toBe(303);
  return cookieOf(response);
}

/** Presses a button on /setup. */
export async function press(cookie: string, action: string, fields: Record<string, string> = {}): Promise<Response> {
  const page = await (await get("/setup", { cookie })).text();
  return postForm(`/setup/${action}`, { form: hidden(page).form!, ...fields }, { cookie, origin: ORIGIN });
}

// Devices

export async function pairingOf(page: Response): Promise<{ code: string; html: string }> {
  const html = await page.text();
  const code = /<p class="code"[^>]*>(\d{3}) (\d{3})<\/p>/.exec(html);
  return { code: code ? code[1]! + code[2]! : "", html };
}

export async function pairPhone(cookie?: string, name = "Pixel 9"): Promise<{ id: string; key: string }> {
  const { code } = await pairingOf(await press(cookie ?? (await session()), "pair"));
  const response = await post("/api/pair", { code, name, kind: "phone", app: "0.1.0" });
  expect(response.status).toBe(200);
  const { device_id, key } = (await response.json()) as { device_id: string; key: string };
  return { id: device_id, key };
}

export async function addLaptop(cookie?: string, name = "Work laptop"): Promise<string> {
  const page = await press(cookie ?? (await session()), "add-laptop", { name });
  return /--key (ckd_\S+)/.exec(await page.text())![1]!;
}

export const hello = (more: Record<string, unknown> = {}) => ({
  type: "hello",
  proto: 1,
  app: "0.1.0",
  rev: 0,
  tz: ZONE,
  permissions: { notifications: true, full_screen: true, exact_alarms: true, usage: true, calendar: true, battery: true },
  ...more,
});

export type Msg = Record<string, any> & { type: string };

export async function sync(key: string, messages: unknown[], greeting: Record<string, unknown> | null = hello()): Promise<Msg[]> {
  const response = await post("/api/sync", { messages: greeting ? [greeting, ...messages] : messages }, { authorization: `Bearer ${key}` });
  expect(response.status).toBe(200);
  return ((await response.json()) as { messages: Msg[] }).messages;
}

export interface Phone {
  socket: WebSocket;
  heard: Msg[];
  closed: { code: number } | null;
  send(message: unknown): void;
  /** The next message of a type that hasn't been taken yet. */
  next(type: string): Promise<Msg>;
}

export async function connect(key: string): Promise<Phone> {
  const response = await get("/api/ws", { authorization: `Bearer ${key}`, upgrade: "websocket" });
  expect(response.status).toBe(101);
  const socket = response.webSocket!;
  const waiting: Msg[] = [];
  const phone: Phone = {
    socket,
    heard: [],
    closed: null,
    send: (message) => socket.send(typeof message === "string" ? message : JSON.stringify(message)),
    async next(type) {
      for (let turn = 0; turn < 500; turn++) {
        const index = waiting.findIndex((message) => message.type === type);
        if (index >= 0) return waiting.splice(index, 1)[0]!;
        await sleep(10);
      }
      throw new Error(`Never heard "${type}". Heard: ${phone.heard.map((message) => message.type).join(", ")}`);
    },
  };
  socket.addEventListener("message", ({ data }) => {
    if (data === "pong") return void phone.heard.push({ type: "pong" }), void waiting.push({ type: "pong" });
    const message = JSON.parse(data as string) as Msg;
    phone.heard.push(message);
    waiting.push(message);
  });
  socket.addEventListener("close", ({ code }) => (phone.closed = { code }));
  socket.accept();
  return phone;
}

/** A connected phone that says at once that it follows every rule it is sent. */
export async function obedientPhone(key: string, next: (rule: Msg) => object = () => ({})): Promise<Phone> {
  const phone = await connect(key);
  phone.socket.addEventListener("message", ({ data }) => {
    if (data === "pong") return;
    const message = JSON.parse(data as string) as Msg;
    if (message.type === "rules") phone.send(armed(message, next));
  });
  phone.send(hello());
  await phone.next("laptop");
  return phone;
}

export const armed = (rules: Msg, next: (rule: Msg) => object = () => ({})) => ({
  type: "armed",
  rev: rules.rev,
  sleep_start: null,
  rules: rules.rules.map((rule: Msg) => ({ id: rule.id, version: rule.version, next_at: at("2026-12-15T06:30"), date: "2026-12-15", note: null, ...next(rule) })),
});

export const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

export async function until(check: () => boolean): Promise<void> {
  for (let turn = 0; turn < 500 && !check(); turn++) await sleep(10);
  expect(check()).toBe(true);
}

// Agents

export async function register(more: Record<string, unknown> = {}, ip = "192.0.2.9"): Promise<Response> {
  return post("/oauth/register", { client_name: "Test agent", redirect_uris: [REDIRECT], ...more }, { "cf-connecting-ip": ip });
}

export const newClient = async (more: Record<string, unknown> = {}) => ((await (await register(more)).json()) as { client_id: string }).client_id;

export async function ask(clientId: string, more: Record<string, string> = {}): Promise<Record<string, string>> {
  return {
    response_type: "code",
    client_id: clientId,
    redirect_uri: REDIRECT,
    code_challenge: await sha256(VERIFIER),
    code_challenge_method: "S256",
    state: "state-1",
    resource: `${ORIGIN}/mcp`,
    ...more,
  };
}

export async function approve(params: Record<string, string>, answer: Record<string, string> = { password: PASSWORD }): Promise<Response> {
  const page = await get(`/oauth/authorize?${new URLSearchParams(params)}`);
  const html = await page.text();
  if (page.status !== 200) throw new Error(`No approval page: ${html}`);
  return postForm("/oauth/authorize", { ...hidden(html), ...answer }, { cookie: cookieOf(page), origin: ORIGIN, "cf-connecting-ip": "192.0.2.1" });
}

export async function codeFor(clientId: string, more: Record<string, string> = {}): Promise<string> {
  const response = await approve(await ask(clientId, more));
  expect(response.status).toBe(303);
  return new URL(response.headers.get("location")!).searchParams.get("code")!;
}

export const exchange = (clientId: string, code: string, more: Record<string, string> = {}) =>
  postForm("/oauth/token", { grant_type: "authorization_code", client_id: clientId, code, code_verifier: VERIFIER, redirect_uri: REDIRECT, resource: `${ORIGIN}/mcp`, ...more });

export const refresh = (clientId: string, token: string, more: Record<string, string> = {}) =>
  postForm("/oauth/token", { grant_type: "refresh_token", client_id: clientId, refresh_token: token, ...more });

export interface Tokens {
  access_token: string;
  refresh_token: string;
  client: string;
}

export async function agent(name = "Test agent"): Promise<Tokens> {
  const client = await newClient({ client_name: name });
  const response = await exchange(client, await codeFor(client));
  expect(response.status).toBe(200);
  return { ...((await response.json()) as Tokens), client };
}

export const mcp = (token: string, method: string, params: object = {}, headers: Record<string, string> = {}) =>
  post("/mcp", { jsonrpc: "2.0", id: 1, method, params }, { authorization: `Bearer ${token}`, accept: "application/json, text/event-stream", ...headers });

export interface ToolAnswer {
  text: string;
  data: Record<string, any>;
  isError: boolean;
}

export async function use(token: string, name: string, args: object = {}): Promise<ToolAnswer> {
  const response = await mcp(token, "tools/call", { name, arguments: args });
  expect(response.status).toBe(200);
  const { result } = (await response.json()) as { result: { content: { text: string }[]; structuredContent: Record<string, any>; isError?: boolean } };
  return { text: result.content.map((part) => part.text).join("\n"), data: result.structuredContent, isError: result.isError ?? false };
}
