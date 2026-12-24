/** The object's SQLite database. Anything read as a whole is kept as JSON in one row, because rows are what the free plan counts. */

const SCHEMA = `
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

type Value = string | number | null;

export class Db {
  readonly #sql: SqlStorage;

  constructor(sql: SqlStorage) {
    this.#sql = sql;
    sql.exec(SCHEMA);
  }

  rows<T>(query: string, ...values: Value[]): T[] {
    return this.#sql.exec(query, ...values).toArray() as T[];
  }

  row<T>(query: string, ...values: Value[]): T | undefined {
    return this.rows<T>(query, ...values)[0];
  }

  run(query: string, ...values: Value[]): void {
    this.#sql.exec(query, ...values).toArray();
  }

  count(table: "clients" | "tries" | "rules" | "sessions"): number {
    return this.row<{ n: number }>(`SELECT COUNT(*) AS n FROM ${table}`)!.n;
  }

  /** Single values, kept as JSON. */
  get<T>(key: string): T | undefined {
    const row = this.row<{ value: string }>("SELECT value FROM kv WHERE key = ?", key);
    return row && (JSON.parse(row.value) as T);
  }

  set(key: string, value: unknown): void {
    this.run("INSERT INTO kv (key, value) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value", key, JSON.stringify(value));
  }

  delete(...keys: string[]): void {
    for (const key of keys) this.run("DELETE FROM kv WHERE key = ?", key);
  }
}
