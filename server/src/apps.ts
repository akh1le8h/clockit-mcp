import type { Hub } from "./hub.ts";
import type { Category } from "./routine.ts";
import type { Choices } from "./totals.ts";
import { oneLine, Problem } from "./util.ts";

/** What the owner says each app counts as. An app without a row depends: the agent judges it by what else was going on. */

export const APP_CATEGORIES = ["productive", "personal", "wasted", "depends"] as const;
export type AppCategory = (typeof APP_CATEGORIES)[number];
export const MAX_CHOICES = 500;
/** Many small apps added up. Nobody can say what they count as. */
export const OTHER = "other";

export function choicesOf(hub: Hub): Choices {
  return new Map(hub.db.rows<{ pkg: string; category: Category }>("SELECT pkg, category FROM apps").map(({ pkg, category }) => [pkg, category]));
}

/** Names of the apps the owner has chosen for, also of those not used lately. */
export const chosenNames = (hub: Hub) => new Map(hub.db.rows<{ pkg: string; name: string }>("SELECT pkg, name FROM apps").map(({ pkg, name }) => [pkg, name]));

export const appsMessage = (hub: Hub) => ({ type: "apps", categories: Object.fromEntries(choicesOf(hub)) });

/** Stores all of them or none, and tells the phone. */
export function choose(hub: Hub, wanted: { pkg: unknown; name: unknown; category: unknown }[]): void {
  const now = choicesOf(hub);
  const next = new Map(now);
  const checked = wanted.map(({ pkg, name, category }) => {
    if (typeof pkg !== "string" || !pkg || pkg.length > 200) throw new Problem("invalid", "The app's package name is missing or wrong.");
    if (pkg === OTHER) throw new Problem("invalid", '"other" is many small apps added up. It always depends.');
    const known = APP_CATEGORIES.find((one) => one === category);
    if (!known) throw new Problem("invalid", `category must be one of ${APP_CATEGORIES.join(", ")}.`);
    if (known === "depends") next.delete(pkg);
    else next.set(pkg, known);
    return { pkg, name: (typeof name === "string" && oneLine(name, 100)) || pkg, category: known };
  });
  if (next.size > MAX_CHOICES && next.size > now.size) throw new Problem("too_many", `At most ${MAX_CHOICES} apps can have a category. Set some back to depends first.`);
  let changed = false;
  for (const { pkg, name, category } of checked) {
    if ((now.get(pkg) ?? "depends") === category) continue;
    changed = true;
    if (category === "depends") hub.db.run("DELETE FROM apps WHERE pkg = ?", pkg);
    else hub.db.run("INSERT OR REPLACE INTO apps (pkg, name, category) VALUES (?, ?, ?)", pkg, name, category);
  }
  if (changed) hub.push(appsMessage(hub));
}
