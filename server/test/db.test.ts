import { describe, expect, it } from "vitest";
import { Db, MIGRATIONS } from "../src/db.ts";
import { SIGNED_IN } from "../src/hub.ts";
import { agent, freshServer, inHub, NOW } from "./helpers.ts";

freshServer();

/** The database as the first servers made it, before versions were noted. Not to be updated. */
const FIRST = `
CREATE TABLE IF NOT EXISTS kv (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS rules (id TEXT PRIMARY KEY, json TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS ops (id TEXT PRIMARY KEY, at INTEGER NOT NULL, answer TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS fired (id TEXT PRIMARY KEY, at INTEGER NOT NULL, json TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS days (date TEXT PRIMARY KEY, json TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS routines (date TEXT PRIMARY KEY, updated_at INTEGER NOT NULL, json TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY, kind TEXT NOT NULL, name TEXT NOT NULL, hash TEXT NOT NULL,
  created_at INTEGER NOT NULL, last_seen INTEGER, app TEXT
) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS laptop_use (device_id TEXT PRIMARY KEY, json TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS laptop_days (date TEXT PRIMARY KEY, ms INTEGER NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS clients (
  id TEXT PRIMARY KEY, name TEXT NOT NULL, redirects TEXT NOT NULL,
  created_at INTEGER NOT NULL, finished_at INTEGER, last_used INTEGER
) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS tokens (
  hash TEXT PRIMARY KEY, kind TEXT NOT NULL, family TEXT NOT NULL, client_id TEXT NOT NULL, resource TEXT NOT NULL,
  created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL, used_at INTEGER, parent TEXT, redirect TEXT, challenge TEXT
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS tokens_family ON tokens (family);
CREATE INDEX IF NOT EXISTS tokens_client ON tokens (client_id);
CREATE TABLE IF NOT EXISTS sessions (hash TEXT PRIMARY KEY, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS browsers (hash TEXT PRIMARY KEY, expires_at INTEGER NOT NULL, tries INTEGER NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS tries (
  key TEXT PRIMARY KEY, count INTEGER NOT NULL, level INTEGER NOT NULL, locked_until INTEGER NOT NULL, at INTEGER NOT NULL
) WITHOUT ROWID;
`;

const emptied = (storage: DurableObjectStorage) => {
  for (const { type, name } of storage.sql.exec<{ type: string; name: string }>("SELECT type, name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name NOT LIKE '\\_cf%' ESCAPE '\\' AND type = 'table'").toArray()) {
    storage.sql.exec(`DROP ${type} ${name}`);
  }
  return storage;
};
/** Tables and indexes with what they are made of. */
const layout = (db: Db) =>
  db.rows<{ name: string; sql: string }>("SELECT name, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY name").map(({ name, sql }) => [name, sql?.replace("IF NOT EXISTS ", "")]);

describe("the database", () => {
  it("brings one from before versions up to date and keeps what is in it", async () => {
    await inHub((_, { storage }) => {
      const fresh = layout(new Db(emptied(storage)));
      emptied(storage).sql.exec(FIRST);
      storage.sql.exec("INSERT INTO kv VALUES ('zone', '\"Asia/Kolkata\"'), ('rev', '7')");
      storage.sql.exec("INSERT INTO rules VALUES ('r_1', '{\"id\":\"r_1\"}')");
      storage.sql.exec("INSERT INTO days VALUES ('2026-12-13', '{}')");
      storage.sql.exec("INSERT INTO devices VALUES ('d_1', 'phone', 'Pixel 9', 'h', 1, 2, '0.1.0')");
      storage.sql.exec("INSERT INTO tokens VALUES ('t_1', 'refresh', 'g_1', 'c_1', 'r', 1, 2, NULL, NULL, NULL, NULL)");
      const db = new Db(storage);
      expect(db.version).toBe(MIGRATIONS.length);
      expect(layout(db)).toEqual(fresh);
      expect([db.get("zone"), db.get("rev")]).toEqual(["Asia/Kolkata", 7]);
      expect(db.rows("SELECT * FROM rules")).toEqual([{ id: "r_1", json: '{"id":"r_1"}' }]);
      expect(db.rows("SELECT date FROM days")).toEqual([{ date: "2026-12-13" }]);
      expect(db.rows("SELECT name, last_seen FROM devices")).toEqual([{ name: "Pixel 9", last_seen: 2 }]);
      expect(db.rows("SELECT hash FROM tokens")).toEqual([{ hash: "t_1" }]);
      // Nothing is done twice.
      expect(new Db(storage).version).toBe(MIGRATIONS.length);
    });
  });

  it("does all of a step or nothing, and tries again next time", async () => {
    await inHub((_, { storage }) => {
      const now = MIGRATIONS.length;
      expect(() => new Db(storage, [...MIGRATIONS, "CREATE TABLE extra (id TEXT); INSERT INTO nowhere VALUES (1);"])).toThrow();
      expect(new Db(storage).version).toBe(now);
      const db = new Db(storage, [...MIGRATIONS, "CREATE TABLE extra (id TEXT)", "ALTER TABLE extra ADD COLUMN more TEXT"]);
      expect(db.version).toBe(now + 2);
      expect(db.rows("SELECT id, more FROM extra")).toEqual([]);
      // Back to an older server.
      expect(new Db(storage).version).toBe(now + 2);
    });
  });

  it("finds signed-in agents without looking at every old token", async () => {
    const { client } = await agent("Helper");
    await inHub((hub, { storage }) => {
      for (let turn = 0; turn < 1440; turn++) hub.db.run("INSERT INTO tokens VALUES (?, 'refresh', 'g_x', ?, 'r', 1, ?, 1, NULL, NULL, NULL)", `h${turn}`, client, NOW + 1e10);
      expect(hub.agents().map(({ name }) => name)).toEqual(["Helper"]);
      const cursor = storage.sql.exec(SIGNED_IN, NOW);
      cursor.toArray();
      expect(cursor.rowsRead).toBeLessThan(10);
    });
  });
});
