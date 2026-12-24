import type { DayFacts } from "./facts.ts";
import type { Block, Category } from "./routine.ts";
import { MINUTE } from "./util.ts";

/**
 * What time counts as, exactly as in docs/PROTOCOL.md, Totals. Never stored: a new choice for an app changes past days
 * too. Everything here is in milliseconds until `inMinutes`.
 */

/** By package name. An app that isn't in it depends. */
export type Choices = ReadonlyMap<string, Category>;

/** `depends` is what neither the owner's choices nor the agent have decided. */
export interface Sum {
  productive: number;
  personal: number;
  wasted: number;
  depends: number;
}

type Facts = { apps: Pick<DayFacts["apps"][number], "pkg" | "ms">[]; sessions: DayFacts["sessions"] };
type Counted = Pick<Block, "from" | "to" | "split" | "by">;

const DECIDED = ["productive", "personal", "wasted"] as const;
const PARTS = [...DECIDED, "depends"] as const;

export const nothing = (): Sum => ({ productive: 0, personal: 0, wasted: 0, depends: 0 });
const decidedIn = (sum: Sum) => sum.productive + sum.personal + sum.wasted;
function add(sum: Sum, more: Sum): void {
  for (const part of PARTS) sum[part] += more[part];
}

/** `amount * share / whole` rounded down, also where the product is too large for a number to be exact. */
const portion = (amount: number, share: number, whole: number) =>
  amount * share <= Number.MAX_SAFE_INTEGER ? Math.floor((amount * share) / whole) : Number((BigInt(amount) * BigInt(share)) / BigInt(whole));

export const categoryOf = (choices: Choices, pkg: string): Category | "depends" => (pkg === "other" ? "depends" : (choices.get(pkg) ?? "depends"));

/** App time between two moments. */
export function phoneTime(facts: Facts | undefined, choices: Choices, from: number, to: number): Sum {
  const sum = nothing();
  for (const session of facts?.sessions ?? []) {
    const overlap = Math.min(session.to, to) - Math.max(session.from, from);
    if (overlap <= 0) continue;
    for (const { pkg, ms } of session.apps) sum[categoryOf(choices, pkg)] += portion(ms, overlap, session.to - session.from);
  }
  return sum;
}

export function blockTime(block: Counted, facts: Facts | undefined, choices: Choices): Sum {
  const said = { ...nothing() };
  for (const part of DECIDED) said[part] = block.split[part] * MINUTE;
  if (block.by === "user") return said;
  const phone = phoneTime(facts, choices, block.from, block.to);
  const room = Math.max(0, block.to - block.from - decidedIn(phone));
  const whole = decidedIn(said);
  if (whole > room) for (const part of DECIDED) said[part] = portion(said[part], room, whole);
  const open = Math.max(0, phone.depends - decidedIn(said));
  add(said, phone);
  return { ...said, depends: open };
}

export function dayTime(facts: Facts | undefined, blocks: readonly Counted[], choices: Choices): Sum {
  const rest = nothing();
  for (const { pkg, ms } of facts?.apps ?? []) rest[categoryOf(choices, pkg)] += ms;
  const sum = nothing();
  for (const block of blocks) {
    add(sum, blockTime(block, facts, choices));
    const inside = phoneTime(facts, choices, block.from, block.to);
    for (const part of PARTS) rest[part] -= inside[part];
  }
  for (const part of PARTS) sum[part] += Math.max(0, rest[part]);
  return sum;
}

/** Half a minute rounds up. */
export const inMinutes = (sum: Sum): Sum => {
  const minutes = nothing();
  for (const part of PARTS) minutes[part] = Math.floor((sum[part] + MINUTE / 2) / MINUTE);
  return minutes;
};
