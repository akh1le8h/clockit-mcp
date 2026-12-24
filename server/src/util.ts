/** The server's clock. Tests move it. */
export const clock = { now: () => Date.now() };

export const SECOND = 1000;
export const MINUTE = 60 * SECOND;
export const HOUR = 60 * MINUTE;
export const DAY = 24 * HOUR;

/** Largest body or socket message accepted. */
export const MAX_BODY = 1_000_000;

/** An error that may be shown as it is. `code` is for programs, `message` for people. */
export class Problem extends Error {
  readonly code: string;
  readonly status: number;
  readonly retryAfter: number | undefined;
  constructor(code: string, message: string, status = 400, retryAfter?: number) {
    super(message);
    this.code = code;
    this.status = status;
    this.retryAfter = retryAfter;
  }
}

const encoder = new TextEncoder();

export function base64url(bytes: Uint8Array): string {
  let text = "";
  for (const byte of bytes) text += String.fromCharCode(byte);
  return btoa(text).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

/** 32 random bytes. Every secret is made of this. */
export const newSecret = () => base64url(crypto.getRandomValues(new Uint8Array(32)));

/** A short random name. Not a secret. */
export function newId(prefix: string): string {
  const alphabet = "abcdefghijklmnopqrstuvwxyz234567";
  let id = prefix;
  for (const byte of crypto.getRandomValues(new Uint8Array(12))) id += alphabet[byte & 31];
  return id;
}

export async function sha256(text: string): Promise<string> {
  return base64url(new Uint8Array(await crypto.subtle.digest("SHA-256", encoder.encode(text))));
}

export async function hmac(key: string, text: string): Promise<string> {
  const k = await crypto.subtle.importKey("raw", encoder.encode(key), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return base64url(new Uint8Array(await crypto.subtle.sign("HMAC", k, encoder.encode(text))));
}

/** Compares two strings without telling through time where they differ. For values of a known length, such as hashes. */
export function same(a: string, b: string): boolean {
  const x = encoder.encode(a);
  const y = encoder.encode(b);
  return x.byteLength === y.byteLength && crypto.subtle.timingSafeEqual(x, y);
}

/**
 * Text that came from outside, made safe to show on one line: no control characters, no invisible or
 * direction-changing ones, no runs of spaces, at most `max` characters.
 */
export function oneLine(text: string, max: number): string {
  const clean = text
    .replace(/[\p{Cc}\p{Zl}\p{Zp}\u2800]+/gu, " ")
    .replace(/(?![\u200c\u200d\ufe0e\ufe0f])[\p{Default_Ignorable_Code_Point}\ufff9-\ufffb]/gu, "")
    .replace(/\s+/g, " ")
    .trim();
  // Joiners and emoji selectors are kept, but they are nothing by themselves.
  return /[^\s\u200c\u200d\ufe0e\ufe0f]/.test(clean) ? cut(clean, max) : "";
}

export function cut(text: string, max: number): string {
  if (text.length <= max) return text;
  // Don't leave half an emoji behind.
  return text.slice(0, max - 1).replace(/[\ud800-\udbff]$/, "").trimEnd() + "…";
}

export const isId = (value: unknown): value is string => typeof value === "string" && /^[A-Za-z0-9_-]{1,64}$/.test(value);

export const isObject = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

/** Reads a body, but never more than `max` bytes of it. */
export async function readBody(request: Request, max = MAX_BODY): Promise<string> {
  const tooLarge = () => new Problem("too_large", "That is more than 1 MB.", 413);
  if (Number(request.headers.get("content-length") ?? 0) > max) throw tooLarge();
  if (!request.body) return "";
  const chunks: Uint8Array[] = [];
  let size = 0;
  for await (const chunk of request.body as ReadableStream<Uint8Array>) {
    size += chunk.byteLength;
    if (size > max) throw tooLarge();
    chunks.push(chunk);
  }
  const all = new Uint8Array(size);
  let at = 0;
  for (const chunk of chunks) {
    all.set(chunk, at);
    at += chunk.byteLength;
  }
  return new TextDecoder().decode(all);
}

export async function readJson(request: Request, max = MAX_BODY): Promise<Record<string, unknown>> {
  const text = await readBody(request, max);
  let value: unknown;
  try {
    value = JSON.parse(text);
  } catch {
    throw new Problem("bad_json", "The body isn't valid JSON.");
  }
  if (!isObject(value)) throw new Problem("bad_json", "The body must be a JSON object.");
  return value;
}

export async function readForm(request: Request): Promise<URLSearchParams> {
  const type = (request.headers.get("content-type") ?? "").split(";")[0]!.trim().toLowerCase();
  if (type !== "application/x-www-form-urlencoded") {
    throw new Problem("invalid_request", "Send this as application/x-www-form-urlencoded.", 415);
  }
  return new URLSearchParams(await readBody(request, 64_000));
}

export function json(body: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      "x-content-type-options": "nosniff",
      ...headers,
    },
  });
}

export function problemJson(problem: Problem): Response {
  return json(
    { error: problem.code, message: problem.message },
    problem.status,
    problem.retryAfter ? { "retry-after": String(problem.retryAfter) } : {},
  );
}

/** Hosts that only exist while developing. Everywhere else, only https counts. 10.0.2.2 is the host as the Android emulator sees it. */
export const isLocalHost = (hostname: string) => ["localhost", "127.0.0.1", "[::1]", "10.0.2.2"].includes(hostname);
