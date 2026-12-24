import type { Hub } from "../hub.ts";
import { authorizePage, messagePage } from "../pages/authorize.ts";
import { redirect } from "../pages/layout.ts";
import { clock, json, MINUTE, newId, newSecret, oneLine, Problem, readForm, readJson, same, sha256 } from "../util.ts";
import { addressOf, limitPerHour } from "./lockout.ts";
import { checkForm, checkOrigin, checkPassword, cookie, FORM_COOKIE, formToken, setCookie, signInIsOn } from "./owner.ts";
import { type Client, drawPair, findToken, GRACE, makeRoomForClient, newCode, type Pair, REFRESH_TIME, revokeFamily, storePair, type Token, UNFINISHED_TIME } from "./tokens.ts";

/** OAuth 2.1 for agents: discovery, registration, approval by the owner, tokens. See "Sign-in" in docs/PROTOCOL.md. */

const MAX_CLIENTS = 50;
const MAX_REGISTRATIONS = 10;
const SCOPE = "clockit";

export const resourceOf = (origin: string) => `${origin}/mcp`;

export const protectedResource = (origin: string) =>
  json({
    resource: resourceOf(origin),
    resource_name: "ClockIt",
    authorization_servers: [origin],
    bearer_methods_supported: ["header"],
    scopes_supported: [SCOPE],
  });

export const authorizationServer = (origin: string) =>
  json({
    issuer: origin,
    authorization_endpoint: `${origin}/oauth/authorize`,
    token_endpoint: `${origin}/oauth/token`,
    registration_endpoint: `${origin}/oauth/register`,
    revocation_endpoint: `${origin}/oauth/revoke`,
    response_types_supported: ["code"],
    response_modes_supported: ["query"],
    grant_types_supported: ["authorization_code", "refresh_token"],
    token_endpoint_auth_methods_supported: ["none"],
    revocation_endpoint_auth_methods_supported: ["none"],
    code_challenge_methods_supported: ["S256"],
    scopes_supported: [SCOPE],
    authorization_response_iss_parameter_supported: true,
  });

/** Errors of the token, revocation and registration endpoints have their own shape (RFC 6749, 5.2). */
export const oauthError = (problem: Problem) =>
  json(
    { error: problem.code, error_description: problem.message },
    problem.status,
    problem.retryAfter ? { "retry-after": String(problem.retryAfter) } : {},
  );

// Registration

/** https, or http back to the same computer. Host names are held to plain characters, because they end up on a page. */
export function isRedirect(text: unknown): text is string {
  if (typeof text !== "string" || text.length > 1000 || !/^[\x21-\x7e]+$/.test(text) || /[\\<>"'`#]/.test(text)) return false;
  if (!/^https?:\/\/[^/]/.test(text)) return false;
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    return false;
  }
  if (url.username || url.password || text.slice(0, text.indexOf("/", 8) >>> 0).includes("@")) return false;
  const plainHost = /^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)*[a-z0-9]([a-z0-9-]*[a-z0-9])?$/.test(url.hostname);
  if (url.protocol === "https:") return plainHost;
  return url.protocol === "http:" && isLoopback(url.hostname);
}

const isLoopback = (hostname: string) => ["localhost", "127.0.0.1", "[::1]"].includes(hostname);

export async function register(hub: Hub, request: Request): Promise<Response> {
  const address = addressOf(request);
  limitPerHour(hub.db, clock.now(), "register", address, MAX_REGISTRATIONS);
  const body = await readJson(request, 20_000);
  const redirects = body.redirect_uris;
  if (!Array.isArray(redirects) || redirects.length < 1 || redirects.length > 10 || !redirects.every(isRedirect)) {
    throw new Problem("invalid_redirect_uri", "redirect_uris must be 1 to 10 addresses with https://, or http:// on localhost.");
  }
  if (Array.isArray(body.grant_types) && !body.grant_types.includes("authorization_code")) {
    throw new Problem("invalid_client_metadata", "Only the authorization_code grant is supported.");
  }
  const now = clock.now();
  hub.db.run("DELETE FROM clients WHERE finished_at IS NULL AND created_at <= ?", now - UNFINISHED_TIME);
  if (!makeRoomForClient(hub, MAX_CLIENTS)) {
    throw new Problem("invalid_client_metadata", `This server already has ${MAX_CLIENTS} agents. Sign some out at /setup first.`);
  }
  const id = newId("c_");
  const name = (typeof body.client_name === "string" && oneLine(body.client_name, 60)) || "An app without a name";
  hub.db.run("INSERT INTO clients (id, name, redirects, created_at) VALUES (?, ?, ?, ?)", id, name, JSON.stringify(redirects), now);
  return json(
    {
      client_id: id,
      client_id_issued_at: Math.floor(now / 1000),
      client_name: name,
      redirect_uris: redirects,
      grant_types: ["authorization_code", "refresh_token"],
      response_types: ["code"],
      token_endpoint_auth_method: "none",
      scope: SCOPE,
    },
    201,
  );
}

function findClient(hub: Hub, id: string): Client | undefined {
  const client = hub.db.row<Client>("SELECT * FROM clients WHERE id = ?", id);
  return client && (client.finished_at !== null || client.created_at > clock.now() - UNFINISHED_TIME) ? client : undefined;
}

// Approval

export interface Ask {
  client: Client;
  redirect: string;
  state: string | null;
  challenge: string;
}

/** Every parameter at most once (RFC 6749, 3.1). */
function single(params: URLSearchParams, name: string): string | null {
  const values = params.getAll(name);
  if (values.length > 1) throw new Problem("invalid_request", `The parameter ${name} was sent twice.`);
  return values[0] ?? null;
}

function checkResource(params: URLSearchParams, origin: string): void {
  for (const value of params.getAll("resource")) {
    if (value.replace(/\/$/, "") !== resourceOf(origin)) {
      throw new Problem("invalid_target", `This server only gives access to ${resourceOf(origin)}.`);
    }
  }
}

/**
 * Reads an authorization request. What is wrong with it is shown here and never sent back by redirect: anyone can
 * register an app, so an automatic redirect would let anyone use this server to send people elsewhere.
 */
function readAsk(hub: Hub, params: URLSearchParams, origin: string): Ask {
  const client = findClient(hub, single(params, "client_id") ?? "");
  if (!client) throw new Problem("invalid_client", "This server doesn't know that app. Remove ClockIt from your agent and add it again.");
  const to = single(params, "redirect_uri");
  if (!to || !(JSON.parse(client.redirects) as string[]).includes(to)) {
    throw new Problem("invalid_request", "The address to return to isn't the one the app registered.");
  }
  if (single(params, "response_type") !== "code") throw new Problem("unsupported_response_type", "The app asked for something other than a code.");
  const challenge = single(params, "code_challenge") ?? "";
  if (single(params, "code_challenge_method") !== "S256" || !/^[A-Za-z0-9_-]{43}$/.test(challenge)) {
    throw new Problem("invalid_request", "The app must use PKCE with S256.");
  }
  const state = single(params, "state");
  if (state !== null && state.length > 4000) throw new Problem("invalid_request", "The app sent a state that is too long.");
  checkResource(params, origin);
  return { client, redirect: to, state, challenge };
}

const ASK_FIELDS = ["response_type", "client_id", "redirect_uri", "code_challenge", "code_challenge_method", "state", "resource", "scope"];

/** Ties the form to exactly what the page showed. */
const purposeOf = (ask: Ask) => JSON.stringify(["authorize", ask.client.id, ask.redirect, ask.state, ask.challenge]);

function backTo(ask: Ask, origin: string, answer: Record<string, string>, cookies: string[] = []): Response {
  const query = new URLSearchParams(answer);
  if (ask.state !== null) query.set("state", ask.state);
  query.set("iss", origin);
  return redirect(`${ask.redirect}${ask.redirect.includes("?") ? "&" : "?"}${query}`, cookies);
}

export async function authorize(hub: Hub, request: Request, origin: string): Promise<Response> {
  const problemPage = (problem: Problem) => messagePage("Can't connect this app", problem.message, problem.status);
  if (!signInIsOn(hub)) return messagePage("Sign-in is off", "Open /setup on this server to see how to turn it on.", 403, { href: "/setup", text: "Open setup" });

  let params: URLSearchParams;
  let ask: Ask;
  try {
    params = request.method === "POST" ? await readForm(request) : new URL(request.url).searchParams;
    ask = readAsk(hub, params, origin);
  } catch (error) {
    if (error instanceof Problem) return problemPage(error);
    throw error;
  }

  const purpose = purposeOf(ask);
  const fields = ASK_FIELDS.flatMap((name): [string, string][] => {
    const value = params.get(name);
    return value === null ? [] : [[name, value]];
  });
  const show = async (error?: Problem) => {
    const bound = cookie(request, FORM_COOKIE) || newSecret();
    return authorizePage({
      name: ask.client.name,
      host: new URL(ask.redirect).host,
      local: isLoopback(new URL(ask.redirect).hostname),
      fields: [...fields, ["form", await formToken(hub, bound, purpose)]],
      cookie: setCookie(FORM_COOKIE, bound, (30 * MINUTE) / 1000, "Lax"),
      error,
    });
  };
  if (request.method !== "POST") return show();
  let browser: string;

  try {
    checkOrigin(request, origin);
    await checkForm(hub, cookie(request, FORM_COOKIE), purpose, params.get("form"));
    if (params.get("answer") === "cancel") return backTo(ask, origin, { error: "access_denied", error_description: "The owner said no." });
    browser = await checkPassword(hub, request, params.get("password") ?? "");
  } catch (error) {
    if (error instanceof Problem) return show(error);
    throw error;
  }
  const code = await newCode(hub, ask.client.id, resourceOf(origin), ask.redirect, ask.challenge);
  return backTo(ask, origin, { code }, [browser]);
}

// Tokens

const badGrant = () => new Problem("invalid_grant", "This code or token is wrong, used or expired. Sign in again.");

const answer = (pair: Pair) =>
  json({ access_token: pair.access, token_type: "Bearer", expires_in: 3600, refresh_token: pair.refresh, scope: SCOPE });

export async function token(hub: Hub, request: Request, origin: string): Promise<Response> {
  const params = await readForm(request);
  const clientId = single(params, "client_id") ?? "";
  checkResource(params, origin);
  if (!findClient(hub, clientId)) throw new Problem("invalid_client", "This server doesn't know that client_id. Register again.", 401);
  switch (single(params, "grant_type")) {
    case "authorization_code":
      return byCode(hub, params, clientId, origin);
    case "refresh_token":
      return byRefresh(hub, params, clientId, origin);
    default:
      throw new Problem("unsupported_grant_type", "Use authorization_code or refresh_token.");
  }
}

async function byCode(hub: Hub, params: URLSearchParams, clientId: string, origin: string): Promise<Response> {
  const verifier = single(params, "code_verifier") ?? "";
  const [hash, challenge, pair] = await Promise.all([sha256(single(params, "code") ?? ""), sha256(verifier), drawPair()]);
  // From here on nothing waits, so two requests can't both use the code.
  const now = clock.now();
  const code = findToken(hub, hash);
  if (!code || code.kind !== "code") throw badGrant();
  if (code.used_at !== null) {
    revokeFamily(hub, code.family);
    throw badGrant();
  }
  if (code.expires_at <= now) throw badGrant();
  // Used from now on, whatever comes of it. It is kept as long as the sign-in may last, to notice a second use.
  hub.db.run("UPDATE tokens SET used_at = ?, expires_at = ? WHERE hash = ?", now, now + REFRESH_TIME, hash);
  const right =
    code.client_id === clientId &&
    code.redirect === single(params, "redirect_uri") &&
    code.resource === resourceOf(origin) &&
    /^[A-Za-z0-9._~-]{43,128}$/.test(verifier) &&
    same(challenge, code.challenge ?? "");
  if (!right) throw badGrant();
  storePair(hub, code, pair);
  return answer(pair);
}

async function byRefresh(hub: Hub, params: URLSearchParams, clientId: string, origin: string): Promise<Response> {
  const [hash, pair] = await Promise.all([sha256(single(params, "refresh_token") ?? ""), drawPair()]);
  const now = clock.now();
  const old = findToken(hub, hash);
  if (!old || old.kind !== "refresh" || old.client_id !== clientId || old.resource !== resourceOf(origin)) throw badGrant();
  if (old.expires_at <= now) throw badGrant();
  const usedChild = (parent: string | null) =>
    parent !== null && hub.db.row("SELECT 1 FROM tokens WHERE family = ? AND parent = ? AND kind = 'refresh' AND used_at IS NOT NULL AND hash <> ?", old.family, parent, hash) !== undefined;
  // Honoured again for a moment in case our answer got lost, but not once the token that replaced it was used.
  const replay = old.used_at !== null && (now - old.used_at > GRACE || usedChild(hash));
  // Two tokens came from the same one during that moment, and both are being used: someone else has a copy.
  if (replay || usedChild(old.parent)) {
    revokeFamily(hub, old.family);
    throw badGrant();
  }
  if (old.used_at === null) hub.db.run("UPDATE tokens SET used_at = ? WHERE hash = ?", now, hash);
  storePair(hub, old, pair);
  return answer(pair);
}

/** RFC 7009. Says the same thing whether the token existed or not. */
export async function revoke(hub: Hub, request: Request): Promise<Response> {
  const params = await readForm(request);
  const hash = await sha256(single(params, "token") ?? "");
  const found = findToken(hub, hash);
  const clientId = single(params, "client_id");
  if (found && (clientId === null || clientId === found.client_id)) revokeFamily(hub, found.family);
  return json({});
}

// Access

/** The agent behind a request to /mcp, or a 401 that tells it where to sign in. */
export async function agentOf(hub: Hub, request: Request, origin: string): Promise<Client | Response> {
  const bearer = /^Bearer (cka_[A-Za-z0-9_-]{43})$/i.exec(request.headers.get("authorization") ?? "")?.[1];
  const found: Token | undefined = bearer ? findToken(hub, await sha256(bearer)) : undefined;
  if (found?.kind === "access" && found.expires_at > clock.now() && found.resource === resourceOf(origin)) {
    const client = findClient(hub, found.client_id);
    if (client) return client;
  }
  const where = `resource_metadata="${origin}/.well-known/oauth-protected-resource/mcp"`;
  const why = request.headers.has("authorization") ? `error="invalid_token", error_description="Expired or revoked", ` : "";
  return json({ error: "unauthorized", message: "Sign in first." }, 401, { "www-authenticate": `Bearer ${why}${where}` });
}
