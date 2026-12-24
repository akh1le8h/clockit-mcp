import type { Db } from "../db.ts";
import { DAY, HOUR, MINUTE, Problem, SECOND } from "../util.ts";

/**
 * Counts wrong tries per address and locks. A try is written down *before* it is checked and taken back when it was
 * right, so that many requests at once can't slip past the count.
 */

interface Row {
  count: number;
  level: number;
  locked_until: number;
  at: number;
}

const FIRST_LOCK = 15 * MINUTE;
const LONGEST_LOCK = DAY;
const EVERYWHERE = { tries: 30, within: HOUR, lock: 15 * MINUTE };
const MAX_ROWS = 2000;

/** Only this header counts: Cloudflare sets it and overwrites whatever a client sends. IPv6 addresses count per /64. */
export function addressOf(request: Request): string {
  const ip = (request.headers.get("cf-connecting-ip") ?? "").trim().toLowerCase();
  if (!ip) return "unknown";
  if (!ip.includes(":")) return ip.slice(0, 45);
  const mapped = ip.match(/^::ffff:(\d+\.\d+\.\d+\.\d+)$/);
  if (mapped) return mapped[1]!;
  const [head = "", tail] = ip.split("::");
  const left = head ? head.split(":") : [];
  const right = tail ? tail.split(":") : [];
  const groups = tail === undefined ? left : [...left, ...Array<string>(Math.max(0, 8 - left.length - right.length)).fill("0"), ...right];
  return groups.slice(0, 4).map((group) => group.replace(/^0+(?=.)/, "").slice(0, 4)).join(":") + "::/64";
}

const locked = (until: number, now: number) => {
  const seconds = Math.ceil((until - now) / SECOND);
  const minutes = Math.ceil(seconds / 60);
  const wait = minutes < 120 ? `${minutes} ${minutes === 1 ? "minute" : "minutes"}` : `${Math.ceil(minutes / 60)} hours`;
  return new Problem("locked", `Too many wrong tries. Try again in ${wait}.`, 429, seconds);
};

/**
 * Notes a try in `space` ("password", "pair") from `address`. Throws when locked. Returns a function to call when the
 * try turns out to be right.
 */
export function noteTry(db: Db, now: number, space: string, address: string, limit: number, countEverywhere = false): () => void {
  const key = `${space}:${address}`;
  const before = db.row<Row>("SELECT * FROM tries WHERE key = ?", key);
  if (before && before.locked_until > now) throw locked(before.locked_until, now);

  const allKey = `tries:${space}`;
  const all = countEverywhere ? (db.get<{ times: number[]; until: number }>(allKey) ?? { times: [], until: 0 }) : null;
  if (all && all.until > now) throw locked(all.until, now);

  // A day without a wrong try, counted from the end of the last lock, wipes the slate.
  const fresh = !before || now - Math.max(before.at, before.locked_until) > DAY;
  let count = (fresh ? 0 : before.count) + 1;
  let level = fresh ? 0 : before.level;
  let until = 0;
  if (count >= limit) {
    until = now + Math.min(FIRST_LOCK * 2 ** level, LONGEST_LOCK);
    level += 1;
    count = 0;
  }
  if (!before) makeRoom(db, now);
  db.run("INSERT OR REPLACE INTO tries (key, count, level, locked_until, at) VALUES (?, ?, ?, ?, ?)", key, count, level, until, now);

  if (all) {
    const times = [...all.times.filter((time) => time > now - EVERYWHERE.within), now];
    db.set(allKey, { times: times.slice(-EVERYWHERE.tries), until: times.length >= EVERYWHERE.tries ? now + EVERYWHERE.lock : 0 });
  }

  return () => {
    db.run("DELETE FROM tries WHERE key = ?", key);
    if (!countEverywhere) return;
    const state = db.get<{ times: number[]; until: number }>(allKey);
    if (!state) return;
    const mine = state.times.lastIndexOf(now);
    if (mine >= 0) state.times.splice(mine, 1);
    db.set(allKey, { times: state.times, until: state.times.length < EVERYWHERE.tries ? 0 : state.until });
  };
}

/** At most `limit` of something per hour and address. */
export function limitPerHour(db: Db, now: number, space: string, address: string, limit: number): void {
  const key = `${space}:${address}`;
  const row = db.row<Row>("SELECT * FROM tries WHERE key = ?", key);
  const running = row && now - row.at < HOUR;
  if (running && row.count >= limit) {
    throw new Problem("rate_limited", "Too many requests from this address. Try again later.", 429, Math.ceil((row.at + HOUR - now) / SECOND));
  }
  if (!row) makeRoom(db, now);
  db.run(
    "INSERT OR REPLACE INTO tries (key, count, level, locked_until, at) VALUES (?, ?, 0, 0, ?)",
    key,
    running ? row.count + 1 : 1,
    running ? row.at : now,
  );
}

/**
 * Someone with many addresses must not fill the disk. Rows that hold a lock go last. Counting reads every row, and
 * what the free plan allows to be read in a day would be gone after 2500 strangers, so only one in 50 has it done.
 */
function makeRoom(db: Db, now: number): void {
  if (Math.random() >= 1 / 50) return;
  if (db.count("tries") < MAX_ROWS) return;
  db.run("DELETE FROM tries WHERE key IN (SELECT key FROM tries ORDER BY locked_until > ?, at LIMIT 400)", now);
}

export function forgetOldTries(db: Db, now: number): void {
  db.run("DELETE FROM tries WHERE at < ? AND locked_until < ?", now - DAY, now - DAY);
}
