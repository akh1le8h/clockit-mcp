import type { Db } from "./db.ts";
import { MAX_RULES, type Rule } from "./rules.ts";
import { clock, Problem } from "./util.ts";

/** The stored rules. Every change gives the rule a new version and the whole list a new `rev`. */
export class Rulebook {
  readonly #db: Db;

  constructor(db: Db) {
    this.#db = db;
  }

  get rev(): number {
    return this.#db.get<number>("rev") ?? 0;
  }

  all(): Rule[] {
    return this.#db
      .rows<{ json: string }>("SELECT json FROM rules")
      .map((row) => JSON.parse(row.json) as Rule)
      .sort((a, b) => a.created_at - b.created_at || (a.id < b.id ? -1 : 1));
  }

  find(id: string): Rule | undefined {
    const row = this.#db.row<{ json: string }>("SELECT json FROM rules WHERE id = ?", id);
    return row && (JSON.parse(row.json) as Rule);
  }

  add(rule: Pick<Rule, "id" | "status" | "title" | "enabled" | "when" | "how" | "repeat" | "prompt">): Rule {
    if (this.#db.count("rules") >= MAX_RULES) {
      throw new Problem("too_many_rules", `There are already ${MAX_RULES} rules, which is the most. Delete some first.`);
    }
    if (this.find(rule.id)) throw new Problem("exists", "There is already a rule with this id.");
    const now = clock.now();
    return this.#store({ ...rule, version: 1, skip_date: null, created_at: now, updated_at: now });
  }

  /** Returns the rule as it is now. A change that changes nothing doesn't count. */
  change(id: string, fields: Partial<Omit<Rule, "id" | "version" | "created_at" | "updated_at">>): Rule {
    const rule = this.find(id);
    if (!rule) throw new Problem("gone", "That rule was deleted.", 404);
    const next = { ...rule, ...fields };
    const differs = (key: keyof Rule) => JSON.stringify(rule[key]) !== JSON.stringify(next[key]);
    if (fields.skip_date === undefined && (differs("when") || differs("repeat"))) next.skip_date = null;
    if (!(Object.keys(next) as (keyof Rule)[]).some(differs)) return rule;
    if (next.skip_date !== rule.skip_date) {
      if (next.skip_date) this.#db.set(`skip:${id}`, clock.now());
      else this.#db.delete(`skip:${id}`);
    }
    return this.#store({ ...next, version: rule.version + 1, updated_at: clock.now() });
  }

  /** When its skip was set, or null when it has none. */
  skippedAt(id: string): number | null {
    return this.#db.get<number>(`skip:${id}`) ?? null;
  }

  remove(id: string): Rule {
    const rule = this.find(id);
    if (!rule) throw new Problem("gone", "That rule was deleted.", 404);
    this.#db.run("DELETE FROM rules WHERE id = ?", id);
    if (rule.skip_date) this.#db.delete(`skip:${id}`);
    this.#db.set("rev", this.rev + 1);
    return rule;
  }

  #store(rule: Rule): Rule {
    const { id, version, status, title, enabled, when, how, repeat, skip_date, prompt, created_at, updated_at } = rule;
    const whole: Rule = { id, version, status, title, enabled, when, how, repeat, skip_date, prompt, created_at, updated_at };
    this.#db.run("INSERT OR REPLACE INTO rules (id, json) VALUES (?, ?)", id, JSON.stringify(whole));
    this.#db.set("rev", this.rev + 1);
    return whole;
  }
}
