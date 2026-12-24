import type { Hub } from "../hub.ts";
import { clock, hmac, HOUR, MINUTE, newSecret, Problem, same, sha256 } from "../util.ts";
import { addressOf, noteTry } from "./lockout.ts";
import { fingerprint, isStrong, matches } from "./password.ts";
import { signOutAgents } from "./tokens.ts";

/** The owner in a browser: password, setup sessions, and the tokens that protect forms. */

export const SESSION_COOKIE = "__Host-clockit";
export const FORM_COOKIE = "__Host-clockit-form";
const SESSION_TIME = HOUR;
const FORM_TIME = 30 * MINUTE;
const MAX_SESSIONS = 20;

/** `wrangler secret put` fed from a file often leaves a line break at the end. */
const passwordOf = (hub: Hub) => (typeof hub.env.OWNER_PASSWORD === "string" ? hub.env.OWNER_PASSWORD.replace(/\r?\n$/, "") : "");

export const signInIsOn = (hub: Hub) => isStrong(passwordOf(hub));

/**
 * Signs everything out when the owner password isn't the one from last time. Runs before anything that trusts a
 * token or session. The work is done once per password and life of the object.
 */
export class PasswordWatch {
  #password: string | null = null;
  #check: Promise<void> | null = null;

  ready(hub: Hub): Promise<void> {
    const password = passwordOf(hub);
    if (this.#check === null || this.#password !== password) {
      this.#password = password;
      this.#check = this.#compare(hub, password).catch((error: unknown) => {
        this.#check = null;
        throw error;
      });
    }
    return this.#check;
  }

  async #compare(hub: Hub, password: string): Promise<void> {
    const { db } = hub;
    const last = db.get<{ salt: string; print: string }>("password");
    if (last && same(await fingerprint(password, last.salt), last.print)) return;
    const salt = newSecret();
    const print = await fingerprint(password, salt);
    db.set("password", { salt, print });
    db.delete("form_key");
    if (last) {
      signOutAgents(hub);
      // Whoever knew the old password may have opened it.
      db.delete("pairing");
    }
    db.run("DELETE FROM sessions");
  }
}

/** Checks the password, counting wrong tries. Throws a Problem when it is wrong, locked or sign-in is off. */
export async function checkPassword(hub: Hub, request: Request, typed: string): Promise<void> {
  if (!signInIsOn(hub)) throw new Problem("sign_in_off", "Sign-in is off until the owner password is set to a better one.", 403);
  const right = noteTry(hub.db, clock.now(), "password", addressOf(request), 5, true);
  if (typed.length > 1000 || !(await matches(typed, passwordOf(hub)))) {
    throw new Problem("wrong_password", "That isn't the password.", 403);
  }
  right();
}

export function cookie(request: Request, name: string): string {
  for (const part of (request.headers.get("cookie") ?? "").split(";")) {
    const [key, value] = part.trim().split("=", 2);
    if (key === name && value && /^[A-Za-z0-9_-]{43}$/.test(value)) return value;
  }
  return "";
}

export const setCookie = (name: string, value: string, seconds: number, site: "Strict" | "Lax") =>
  `${name}=${value}; Path=/; Max-Age=${seconds}; Secure; HttpOnly; SameSite=${site}`;

/** Starts a setup session and returns its cookie. */
export async function startSession(hub: Hub): Promise<string> {
  const secret = newSecret();
  const hash = await sha256(secret);
  const now = clock.now();
  hub.db.run("DELETE FROM sessions WHERE expires_at <= ?", now);
  hub.db.run("DELETE FROM sessions WHERE hash NOT IN (SELECT hash FROM sessions ORDER BY created_at DESC LIMIT ?)", MAX_SESSIONS - 1);
  hub.db.run("INSERT INTO sessions (hash, created_at, expires_at) VALUES (?, ?, ?)", hash, now, now + SESSION_TIME);
  return setCookie(SESSION_COOKIE, secret, SESSION_TIME / 1000, "Strict");
}

/** The session secret of a signed-in owner, or null. */
export async function session(hub: Hub, request: Request): Promise<string | null> {
  const secret = cookie(request, SESSION_COOKIE);
  if (!secret) return null;
  const row = hub.db.row<{ expires_at: number }>("SELECT expires_at FROM sessions WHERE hash = ?", await sha256(secret));
  return row && row.expires_at > clock.now() ? secret : null;
}

export async function endSession(hub: Hub, secret: string): Promise<string> {
  hub.db.run("DELETE FROM sessions WHERE hash = ?", await sha256(secret));
  return setCookie(SESSION_COOKIE, "", 0, "Strict");
}

/**
 * A token for a hidden form field. It only works together with the cookie in `bound` (the session, or a random one
 * for people who aren't signed in), for one purpose, for half an hour. Nothing is stored.
 */
export async function formToken(hub: Hub, bound: string, purpose: string): Promise<string> {
  const until = clock.now() + FORM_TIME;
  return `${until}.${await sign(hub, bound, purpose, until)}`;
}

export async function checkForm(hub: Hub, bound: string, purpose: string, token: string | null): Promise<void> {
  const [until = "", signature = ""] = (token ?? "").split(".", 2);
  const good = bound !== "" && /^\d{1,16}$/.test(until) && same(signature, await sign(hub, bound, purpose, Number(until)));
  if (!good || Number(until) <= clock.now()) {
    throw new Problem("form_expired", "This page was open for too long. Load it again and retry.", 403);
  }
}

function sign(hub: Hub, bound: string, purpose: string, until: number): Promise<string> {
  let key = hub.db.get<string>("form_key");
  if (!key) hub.db.set("form_key", (key = newSecret()));
  return hmac(key, JSON.stringify([bound, purpose, until]));
}

/** A form post must come from one of our own pages. */
export function checkOrigin(request: Request, origin: string): void {
  if (request.headers.get("origin") !== origin) throw new Problem("wrong_origin", "This form was sent from another site.", 403);
}
