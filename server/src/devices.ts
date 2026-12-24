import type { Hub } from "./hub.ts";
import { clock, MINUTE, newId, newSecret, Problem, same, sha256 } from "./util.ts";

/** The phone and the laptops, and the keys they carry. */

export interface Device {
  id: string;
  kind: "phone" | "laptop";
  name: string;
  hash: string;
  created_at: number;
  last_seen: number | null;
  app: string | null;
}

export const MAX_LAPTOPS = 5;

export const phoneOf = (hub: Hub): Device | null => hub.db.row<Device>("SELECT * FROM devices WHERE kind = 'phone' ORDER BY created_at DESC LIMIT 1") ?? null;

export const laptopsOf = (hub: Hub): Device[] => hub.db.rows<Device>("SELECT * FROM devices WHERE kind = 'laptop' ORDER BY created_at");

export const deviceById = (hub: Hub, id: string) => hub.db.row<Device>("SELECT * FROM devices WHERE id = ?", id);

/** A new key and its hash. Hashing takes a turn of the event loop, so it comes before any decision. */
export async function drawKey(): Promise<{ id: string; key: string; hash: string }> {
  const id = newId("d_");
  const secret = newSecret();
  return { id, key: `ckd_${id}_${secret}`, hash: await sha256(secret) };
}

export function addDevice(hub: Hub, kind: Device["kind"], drawn: { id: string; hash: string }, name: string, app: string | null): void {
  hub.db.run(
    "INSERT INTO devices (id, kind, name, hash, created_at, last_seen, app) VALUES (?, ?, ?, ?, ?, NULL, ?)",
    drawn.id, kind, name, drawn.hash, clock.now(), app,
  );
}

/** Takes effect at once: the key is gone and open sockets are closed. */
export function removeDevice(hub: Hub, device: Device): void {
  hub.db.run("DELETE FROM devices WHERE id = ?", device.id);
  hub.closeSockets(device.id, 4401, "Pair again");
  if (device.kind === "phone") hub.db.delete("armed", "calendar", "permissions");
  else hub.db.run("DELETE FROM laptop_use WHERE device_id = ?", device.id);
}

/** The device behind `Authorization: Bearer ckd_…`. */
export async function deviceOf(hub: Hub, request: Request, kind: Device["kind"]): Promise<Device> {
  const match = /^Bearer ckd_(d_[a-z2-7]{12})_([A-Za-z0-9_-]{43})$/.exec(request.headers.get("authorization") ?? "");
  const hash = await sha256(match?.[2] ?? "");
  const device = match ? deviceById(hub, match[1]!) : undefined;
  if (!device || !same(hash, device.hash)) {
    throw new Problem("unauthorized", kind === "phone" ? "This phone isn't paired any more. Pair it again." : "This key isn't valid any more. Add the laptop again at /setup.", 401);
  }
  if (device.kind !== kind) throw new Problem("wrong_device", `Only a ${kind} can do this.`, 403);
  return device;
}

/** Written at most once a minute, to save writes. */
export function seen(hub: Hub, device: Device): void {
  const now = clock.now();
  if (device.last_seen !== null && now - device.last_seen < MINUTE && now >= device.last_seen) return;
  device.last_seen = now;
  hub.db.run("UPDATE devices SET last_seen = ? WHERE id = ?", now, device.id);
}
