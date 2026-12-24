import { DurableObject } from "cloudflare:workers";
import { beat, forgetOldUse, laptopMessage } from "./activity.ts";
import { forgetOldTries } from "./auth/lockout.ts";
import { agentOf, authorizationServer, authorize, oauthError, protectedResource, register, revoke, token } from "./auth/oauth.ts";
import { PasswordWatch } from "./auth/owner.ts";
import { forgetOldTokens } from "./auth/tokens.ts";
import { Db } from "./db.ts";
import { type Device, deviceById, deviceOf, laptopsOf, seen } from "./devices.ts";
import { answerAgent } from "./mcp/server.ts";
import { pair } from "./pairing.ts";
import { type Line, type Message, receive, rulesMessage } from "./phone.ts";
import { KEEP_DAYS } from "./routine.ts";
import { Rulebook } from "./rulebook.ts";
import { setup } from "./setup.ts";
import { addDays, isZone, toDate } from "./time.ts";
import { clock, DAY, isLocalHost, isObject, json, MAX_BODY, MINUTE, Problem, problemJson, readBody, readJson } from "./util.ts";

const PHONE_TAG = "phone";
const KEEP_OPS = 14 * DAY;
const KEEP_FIRED = 30 * DAY;

/** Asked for with every status, so it has an index of its own: tokens_good. */
export const SIGNED_IN =
  "SELECT id, name, last_used FROM clients WHERE id IN (SELECT client_id FROM tokens WHERE kind = 'refresh' AND used_at IS NULL AND expires_at > ?) ORDER BY last_used DESC";

interface SocketState {
  device: string;
  hello: boolean;
}

/** The one object that holds everything: all state, the phone's socket, and every answer. */
export class Hub extends DurableObject<Env> {
  // The base class has these as protected. The modules around the hub need them.
  declare readonly env: Env;
  readonly db: Db;
  readonly rules: Rulebook;
  readonly password = new PasswordWatch();
  /** When the phone last sent its calendar ("calendar") or a day ("day:2026-12-14"). Forgotten when the object sleeps. */
  readonly heard = new Map<string, number>();
  #zone: string;
  #waiting = new Set<() => void>();
  #telling: ReturnType<typeof setTimeout> | undefined;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.db = new Db(ctx.storage);
    this.rules = new Rulebook(this.db);
    const zone = this.db.get<string>("zone");
    this.#zone = isZone(zone) ? zone : "UTC";
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
    void ctx.blockConcurrencyWhile(async () => {
      if ((await ctx.storage.getAlarm()) === null) await ctx.storage.setAlarm(clock.now() + DAY);
    });
  }

  /** The phone's time zone. UTC until a phone has said hello. */
  get zone(): string {
    return this.#zone;
  }

  set zone(zone: string) {
    this.#zone = zone;
    this.db.set("zone", zone);
  }

  get today(): string {
    return toDate(clock.now(), this.#zone);
  }

  // Requests

  override async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    // Cloudflare only lets the owner's own host names through to this Worker. Outside of development it is always https.
    const origin = isLocalHost(url.hostname) ? url.origin : `https://${url.host}`;
    const path = url.pathname;
    const oauth = path.startsWith("/oauth/") && path !== "/oauth/authorize";
    try {
      return await this.#route(request, path, origin);
    } catch (error) {
      if (error instanceof Problem) return oauth ? oauthError(error) : problemJson(error);
      // Only what kind of error and where. Messages could quote what someone sent.
      console.error("clockit", request.method, path, error instanceof Error ? error.name : "unknown");
      return problemJson(new Problem("server_error", "Something went wrong on the server. Try again.", 500));
    }
  }

  async #route(request: Request, path: string, origin: string): Promise<Response> {
    switch (path) {
      case "/api/ws":
        return this.#connect(request);
      case "/api/sync":
        return this.#sync(request);
      case "/api/activity": {
        const laptop = await deviceOf(this, request, "laptop");
        const body = await readJson(request, 5000);
        // It may have been removed while its request came in.
        if (!deviceById(this, laptop.id)) throw new Problem("unauthorized", "This key isn't valid any more. Add the laptop again at /setup.", 401);
        seen(this, laptop);
        beat(this, laptop, body);
        return json({ ok: true });
      }
      case "/api/pair":
        // A changed password also ends the pairing that was going on.
        await this.password.ready(this);
        return pair(this, request, origin);
      case "/.well-known/oauth-protected-resource":
      case "/.well-known/oauth-protected-resource/mcp":
        return protectedResource(origin);
      case "/.well-known/oauth-authorization-server":
        return authorizationServer(origin);
    }
    // Everything below trusts the owner password or something that came from it.
    await this.password.ready(this);
    switch (path) {
      case "/mcp": {
        const agent = await agentOf(this, request, origin);
        if (agent instanceof Response) return agent;
        const body = await readBody(request);
        // It may have been signed out while its request came in.
        const still = await agentOf(this, request, origin);
        if (still instanceof Response) return still;
        this.#agentSeen(still.id, still.last_used);
        return answerAgent(this, request, body);
      }
      case "/oauth/register":
        return register(this, request);
      case "/oauth/authorize":
        return authorize(this, request, origin);
      case "/oauth/token":
        return token(this, request, origin);
      case "/oauth/revoke":
        return revoke(this, request);
      default:
        return setup(this, request, path, origin);
    }
  }

  async #sync(request: Request): Promise<Response> {
    const phone = await deviceOf(this, request, "phone");
    const { messages } = await readJson(request);
    if (!Array.isArray(messages) || messages.length > 1000) throw new Problem("invalid", "Send up to 1000 messages as {\"messages\":[…]}.");
    const answers: Message[] = [];
    const line: Line = { hello: false, send: (message) => answers.push(message) };
    // The phone may have been removed while its request came in.
    if (!deviceById(this, phone.id)) throw new Problem("unauthorized", "This phone isn't paired any more. Pair it again.", 401);
    if (!receive(this, phone, line, messages)) throw new Problem("app_too_old", "This version of the app is too old for the server. Update it.", 426);
    return json({ messages: answers });
  }

  // Sockets. They sleep with the object: the runtime keeps them open and answers pings.

  async #connect(request: Request): Promise<Response> {
    if (request.headers.get("upgrade")?.toLowerCase() !== "websocket") throw new Problem("upgrade_required", "Connect with a WebSocket.", 426);
    const phone = await deviceOf(this, request, "phone");
    if (!deviceById(this, phone.id)) throw new Problem("unauthorized", "This phone isn't paired any more. Pair it again.", 401);
    this.closeSockets(phone.id, 4408, "Replaced by a newer connection");
    const { 0: client, 1: server } = new WebSocketPair();
    this.ctx.acceptWebSocket(server, [PHONE_TAG]);
    server.serializeAttachment({ device: phone.id, hello: false } satisfies SocketState);
    return new Response(null, { status: 101, webSocket: client });
  }

  override webSocketMessage(socket: WebSocket, data: string | ArrayBuffer): void {
    const state = socket.deserializeAttachment() as SocketState;
    const phone = deviceById(this, state.device);
    if (!phone) return socket.close(4401, "Pair again");
    const send = (message: Message) => socket.send(JSON.stringify(message));
    if (typeof data !== "string") return send({ type: "error", error: "bad_message", message: "Send text, not binary." });
    if (data === "ping") return socket.send("pong");
    if (data.length > MAX_BODY) return socket.close(1009, "Too large");
    let message: unknown;
    try {
      message = JSON.parse(data);
    } catch {
      return send({ type: "error", error: "bad_json", message: "That isn't valid JSON." });
    }
    const line: Line = { hello: state.hello, send };
    try {
      if (!receive(this, phone, line, [message])) return socket.close(4426, "The app is too old");
    } catch (error) {
      console.error("clockit", "socket", error instanceof Error ? error.name : "unknown");
      send({ type: "error", error: "server_error", message: "Something went wrong on the server." });
    }
    if (line.hello !== state.hello) socket.serializeAttachment({ ...state, hello: line.hello } satisfies SocketState);
  }

  override webSocketClose(socket: WebSocket): void {
    this.#left(socket);
  }

  override webSocketError(socket: WebSocket): void {
    this.#left(socket);
  }

  #left(socket: WebSocket): void {
    // The phone may have been gone long before anyone noticed, and what was sent in between is lost. So the last time it
    // was there is its last ping, not now. Its next hello brings what changed since.
    const phone = deviceById(this, (socket.deserializeAttachment() as SocketState).device);
    const ping = this.ctx.getWebSocketAutoResponseTimestamp(socket)?.getTime() ?? 0;
    if (phone && ping > (phone.last_seen ?? 0)) this.db.run("UPDATE devices SET last_seen = ? WHERE id = ?", ping, phone.id);
    try {
      socket.close(1000);
    } catch {
      // It was closed already.
    }
  }

  #sockets(): { socket: WebSocket; state: SocketState }[] {
    return this.ctx
      .getWebSockets(PHONE_TAG)
      .filter((socket) => socket.readyState === WebSocket.OPEN)
      .map((socket) => ({ socket, state: socket.deserializeAttachment() as SocketState }));
  }

  closeSockets(device: string, code: number, reason: string): void {
    for (const { socket, state } of this.#sockets()) if (state.device === device) socket.close(code, reason);
  }

  /** Whether the phone is connected and has said hello. */
  get phoneOnline(): boolean {
    return this.#sockets().some(({ state }) => state.hello);
  }

  /** Sends something to the phone if it is connected. If it isn't, it gets everything with its next hello. */
  push(message: Message): void {
    for (const { socket, state } of this.#sockets()) {
      if (!state.hello) continue;
      try {
        socket.send(JSON.stringify(message));
      } catch {
        // The connection just broke. The phone comes back and asks.
      }
    }
  }

  /** The whole rule list, after a change by an agent. */
  pushRules(): void {
    this.push(rulesMessage(this));
  }

  /**
   * Tells the phone about laptop use, a moment after the last beat. After a time offline, a laptop sends many at once,
   * and the phone should hear of them once.
   */
  tellOfLaptop(): void {
    if (!this.phoneOnline) return;
    clearTimeout(this.#telling);
    this.#telling = setTimeout(() => {
      this.db.set("laptop_told", clock.now());
      this.push(laptopMessage(this));
      this.push(this.status());
    }, 1500);
  }

  // Waiting for the phone. Others go on meanwhile: nothing here holds the object.

  /** Waits until `done` says so, looking again after everything the phone sends. False when time ran out or it is offline. */
  async waitForPhone(done: () => boolean, ms = 3000): Promise<boolean> {
    if (done()) return true;
    if (!this.phoneOnline) return false;
    return new Promise((resolve) => {
      const finish = (result: boolean) => {
        clearTimeout(timer);
        this.#waiting.delete(look);
        resolve(result);
      };
      const look = () => {
        if (done()) finish(true);
      };
      const timer = setTimeout(() => finish(done()), ms);
      this.#waiting.add(look);
    });
  }

  /** Asks the phone for a day or its calendar and waits for it, unless it sent that just now or is offline. */
  async askPhone(what: "calendar" | "day", date?: string): Promise<void> {
    const key = date ? `${what}:${date}` : what;
    const last = this.heard.get(key);
    if (!this.phoneOnline || (last !== undefined && clock.now() - last < MINUTE)) return;
    this.heard.delete(key);
    this.push({ type: "request", what, ...(date && { date }) });
    await this.waitForPhone(() => this.heard.has(key));
  }

  /** The phone said something: see whether anyone was waiting for it. */
  wake(): void {
    for (const look of [...this.#waiting]) look();
  }

  // Agents

  /** Agents that are signed in, last used first. */
  agents(): { id: string; name: string; last_used: number | null }[] {
    return this.db.rows(SIGNED_IN, clock.now());
  }

  status(): Message {
    const agent = this.agents()[0];
    return {
      type: "status",
      agent: { connected: agent !== undefined, name: agent?.name ?? null, last_seen: agent?.last_used ?? null },
      laptops: laptopsOf(this).map(({ id, name, last_seen }) => ({ id, name, last_seen })),
    };
  }

  agentChanged(): void {
    this.push(this.status());
  }

  #agentSeen(id: string, last: number | null): void {
    const now = clock.now();
    if (last !== null && now - last < 5 * MINUTE) return;
    this.db.run("UPDATE clients SET last_used = ? WHERE id = ?", now, id);
    this.agentChanged();
  }

  // Once a day

  override async alarm(): Promise<void> {
    await this.ctx.storage.setAlarm(clock.now() + DAY);
    this.cleanUp();
  }

  cleanUp(): void {
    const now = clock.now();
    const oldest = addDays(this.today, -KEEP_DAYS);
    for (const table of ["days", "routines", "laptop_days"]) this.db.run(`DELETE FROM ${table} WHERE date < ?`, oldest);
    this.db.run("DELETE FROM ops WHERE at < ?", now - KEEP_OPS);
    this.db.run("DELETE FROM fired WHERE at < ?", now - KEEP_FIRED);
    const pairing = this.db.get<unknown>("pairing");
    if (isObject(pairing) && Number(pairing.expires_at) <= now) this.db.delete("pairing");
    forgetOldUse(this, now);
    forgetOldTokens(this, now);
    forgetOldTries(this.db, now);
  }

  removeAll(): void {
    this.db.run("DELETE FROM tokens");
    this.db.run("DELETE FROM clients");
    this.db.run("DELETE FROM browsers");
    this.db.run("DELETE FROM laptop_use");
    this.db.delete("pairing", "armed", "calendar", "permissions");
    const devices = this.db.rows<Device>("SELECT * FROM devices");
    this.db.run("DELETE FROM devices");
    for (const device of devices) this.closeSockets(device.id, 4401, "Pair again");
  }
}
