import { addressOf, noteTry } from "./auth/lockout.ts";
import { resourceOf } from "./auth/oauth.ts";
import { checkOrigin } from "./auth/owner.ts";
import { addDevice, drawKey, phoneOf, removeDevice } from "./devices.ts";
import type { Hub } from "./hub.ts";
import { clock, json, MINUTE, newId, newSecret, oneLine, Problem, readJson, same, sha256 } from "./util.ts";

/** Pairing a phone with a QR code or six digits. One pairing at a time. */

const PAIRING_TIME = 10 * MINUTE;
const MAX_TRIES = 5;
const MAX_TRIES_PER_ADDRESS = 10;

interface Pairing {
  id: string;
  /** Hashes. The one of the code is empty once there were too many wrong tries. */
  code: string;
  secret: string;
  expires_at: number;
  tries: number;
}

/** What only the setup page sees, once. */
export interface NewPairing {
  id: string;
  link: string;
  code: string;
  seconds: number;
}

function sixDigits(): string {
  // Numbers past the last full million would make some codes likelier than others.
  const draw = new Uint32Array(1);
  do crypto.getRandomValues(draw);
  while (draw[0]! >= 4_294_000_000);
  return String(draw[0]! % 1_000_000).padStart(6, "0");
}

export async function startPairing(hub: Hub, origin: string): Promise<NewPairing> {
  const id = newId("p_");
  const code = sixDigits();
  const secret = newSecret();
  const pairing: Pairing = {
    id,
    code: await sha256(`${id}:${code}`),
    secret: await sha256(secret),
    expires_at: clock.now() + PAIRING_TIME,
    tries: 0,
  };
  hub.db.set("pairing", pairing);
  return { id, code, link: `clockit://pair?v=1&u=${encodeURIComponent(origin)}&s=${secret}`, seconds: PAIRING_TIME / 1000 };
}

function current(hub: Hub): Pairing | null {
  const pairing = hub.db.get<Pairing>("pairing");
  return pairing && pairing.expires_at > clock.now() ? pairing : null;
}

export const pairingState = (hub: Hub) => ({ phone: phoneOf(hub)?.id ?? null, pairing: current(hub)?.id ?? null });

export async function pair(hub: Hub, request: Request, origin: string): Promise<Response> {
  // The app sends no Origin. Another site could otherwise have the owner's browser guess until the owner's address is locked.
  if (request.headers.has("origin")) checkOrigin(request, origin);
  const body = await readJson(request, 10_000);
  const secret = typeof body.secret === "string" ? body.secret : null;
  const code = typeof body.code === "string" ? body.code.replace(/[\s-]/g, "") : null;
  if ((body.kind ?? "phone") !== "phone") throw new Problem("invalid", 'kind must be "phone". Laptops are added at /setup.');
  if ((secret === null) === (code === null)) throw new Problem("invalid", "Send either secret or code.");
  const name = (typeof body.name === "string" && oneLine(body.name, 60)) || "Phone";
  const app = (typeof body.app === "string" && oneLine(body.app, 20)) || null;

  const id = hub.db.get<Pairing>("pairing")?.id ?? "";
  const [hash, drawn] = await Promise.all([sha256(secret ?? `${id}:${code}`), drawKey()]);
  // From here on nothing waits, so requests sent all at once are still counted one by one.
  const right = noteTry(hub.db, clock.now(), "pair", addressOf(request), MAX_TRIES_PER_ADDRESS);
  const pairing = current(hub);
  const good = pairing !== null && same(hash, secret === null ? pairing.code : pairing.secret);
  if (!good) {
    if (pairing?.code && code !== null) {
      // Only the six digits die. The secret in the QR code can't be guessed, and strangers shouldn't be able to end it.
      const tries = pairing.tries + 1;
      hub.db.set("pairing", { ...pairing, tries, code: tries >= MAX_TRIES ? "" : pairing.code });
    }
    throw new Problem("bad_code", "That code is wrong, used or expired. Get a new one at /setup.", 403);
  }
  right();
  hub.db.delete("pairing");
  for (let old = phoneOf(hub); old; old = phoneOf(hub)) removeDevice(hub, old);
  addDevice(hub, "phone", drawn, name, app);
  return json({ device_id: drawn.id, key: drawn.key, server: origin, mcp_url: resourceOf(origin) });
}
