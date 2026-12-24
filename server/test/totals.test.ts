import { describe, expect, it } from "vitest";
import cases from "../../docs/vectors/totals.json";
import type { Category } from "../src/routine.ts";
import { blockTime, type Choices, dayTime, inMinutes } from "../src/totals.ts";

describe("totals", () => {
  it.each(cases.map((one) => [one.name, one] as const))("%s", (_, { facts, blocks, categories, block_totals, totals }) => {
    const choices: Choices = new Map(Object.entries(categories) as [string, Category][]);
    const counted = blocks as Parameters<typeof dayTime>[1];
    expect(counted.map((block) => inMinutes(blockTime(block, facts, choices)))).toEqual(block_totals);
    expect(inMinutes(dayTime(facts, counted, choices))).toEqual(totals);
  });
});
