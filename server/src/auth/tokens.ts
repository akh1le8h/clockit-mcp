import type { Hub } from "../hub.ts";
import { clock, DAY, HOUR, MINUTE, newId, newSecret, SECOND, sha256 } from "../util.ts";

/**
 * Authorization codes, access tokens and refresh tokens. Only hashes are stored. Everything that grew out of one
 * sign-in shares a `family`, so that it can be revoked together.
 */

export interface Token {
  hash: string;
  kind: "code" | "access" | "refresh";
  family: string;
  client_id: string;
  resource: string;
  created_at: number;
  expires_at: number;
  used_at: number | null;
  parent: string | null;
  redirect: string | null;
  challenge: string | null;
}

export interface Client {
  id: string;
  name: string;
  redirects: string;
  created_at: number;
  finished_at: number | null;
  last_used: number | null;
}

export const CODE_TIME = 2 * MINUTE;
export const ACCESS_TIME = HOUR;
export const REFRESH_TIME = 60 * DAY;
export const GRACE = 30 * SECOND;
/** An agent that never signed in is forgotten after this. */
export const UNFINISHED_TIME = DAY;
const MAX_PER_FAMILY = 2000;

const INSERT =
  "INSERT INTO tokens (hash, kind, family, client_id, resource, created_at, expires_at, used_at, parent, redirect, challenge) VALUES (?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?)";

export const findToken = (hub: Hub, hash: string) => hub.db.row<Token>("SELECT * FROM tokens WHERE hash = ?", hash);

export function revokeFamily(hub: Hub, family: string): void {
  hub.db.run("DELETE FROM tokens WHERE family = ?", family);
  hub.agentChanged();
}

/** Their registrations stay, so that they can sign in again without being set up from scratch. */
export function signOutAgents(hub: Hub): void {
  hub.db.run("DELETE FROM tokens");
  hub.agentChanged();
}

export function signOutClient(hub: Hub, clientId: string): void {
  hub.db.run("DELETE FROM tokens WHERE client_id = ?", clientId);
  hub.agentChanged();
}

export async function newCode(hub: Hub, clientId: string, resource: string, redirect: string, challenge: string): Promise<string> {
  const code = `ckc_${newSecret()}`;
  const hash = await sha256(code);
  const now = clock.now();
  hub.db.run(INSERT, hash, "code", newId("g_"), clientId, resource, now, now + CODE_TIME, null, redirect, challenge);
  return code;
}

export interface Pair {
  access: string;
  refresh: string;
  accessHash: string;
  refreshHash: string;
}

/** Made before anything is decided, because hashing takes a turn of the event loop and the decision must not. */
export async function drawPair(): Promise<Pair> {
  const access = `cka_${newSecret()}`;
  const refresh = `ckr_${newSecret()}`;
  const [accessHash, refreshHash] = await Promise.all([sha256(access), sha256(refresh)]);
  return { access, refresh, accessHash, refreshHash };
}

/** Stores a new pair that follows from `from`, a code or an earlier refresh token. */
export function storePair(hub: Hub, from: Token, pair: Pair): void {
  const { db } = hub;
  const now = clock.now();
  db.run(INSERT, pair.accessHash, "access", from.family, from.client_id, from.resource, now, now + ACCESS_TIME, from.hash, null, null);
  db.run(INSERT, pair.refreshHash, "refresh", from.family, from.client_id, from.resource, now, now + REFRESH_TIME, from.hash, null, null);
  db.run("DELETE FROM tokens WHERE family = ? AND expires_at <= ?", from.family, now);
  db.run(
    "DELETE FROM tokens WHERE family = ? AND used_at IS NOT NULL AND hash NOT IN (SELECT hash FROM tokens WHERE family = ? ORDER BY created_at DESC LIMIT ?)",
    from.family,
    from.family,
    MAX_PER_FAMILY,
  );
  db.run("UPDATE clients SET finished_at = COALESCE(finished_at, ?), last_used = ? WHERE id = ?", now, now, from.client_id);
  hub.agentChanged();
}

/** Room for one more registration, at the cost of the least useful one. False when all of them are in use. */
export function makeRoomForClient(hub: Hub, max: number): boolean {
  if (hub.db.count("clients") < max) return true;
  const spare = hub.db.row<{ id: string }>(
    "SELECT id FROM clients WHERE NOT EXISTS (SELECT 1 FROM tokens WHERE client_id = clients.id) ORDER BY finished_at IS NOT NULL, COALESCE(last_used, created_at) LIMIT 1",
  );
  if (!spare) return false;
  hub.db.run("DELETE FROM clients WHERE id = ?", spare.id);
  return true;
}

export function forgetOldTokens(hub: Hub, now: number): void {
  hub.db.run("DELETE FROM tokens WHERE expires_at <= ?", now);
  hub.db.run("DELETE FROM sessions WHERE expires_at <= ?", now);
  hub.db.run("DELETE FROM browsers WHERE expires_at <= ?", now);
  hub.db.run("DELETE FROM clients WHERE finished_at IS NULL AND created_at <= ?", now - UNFINISHED_TIME);
}
