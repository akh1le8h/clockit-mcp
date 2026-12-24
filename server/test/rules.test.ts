import { describe, expect, it } from "vitest";
import explainCases from "../../docs/vectors/explain.json";
import validateCases from "../../docs/vectors/validate.json";
import { checkParts, checkRepeat, checkTitle, explain, type Rule, subtitle } from "../src/rules.ts";
import { calendarDate, duration, fromLocal, toLocal } from "../src/time.ts";
import { Problem } from "../src/util.ts";

describe("shared vectors", () => {
  it.each(explainCases)("explains: $name", ({ rule, explanation, subtitle: line }) => {
    expect(explain(rule as unknown as Rule)).toBe(explanation);
    expect(subtitle(rule as unknown as Rule)).toBe(line);
  });

  it.each(validateCases as { name: string; rule: never; ok: boolean; normalized?: unknown }[])("validates: $name", ({ rule, ok, normalized }) => {
    if (!ok) return void expect(() => checkParts(rule)).toThrow(Problem);
    const parts = checkParts(rule);
    if (normalized) expect(parts).toEqual(normalized);
  });
});

describe("messages for agents", () => {
  const wrong = (when: unknown, how: unknown = { type: "alarm" }, repeat: unknown = { type: "daily" }) => {
    try {
      checkParts({ when, how, repeat });
    } catch (error) {
      return (error as Error).message;
    }
    return "";
  };

  it("say where and how", () => {
    expect(wrong({ type: "time", at: "7:00" })).toBe("when.at must be a 24-hour clock time with two digits each, like 07:00.");
    expect(wrong({ type: "sunrise" })).toContain("when.type");
    expect(wrong({ type: "sleep", after_min: 30 })).toMatch(/when\.after_min .*60/);
    expect(wrong({ type: "time" })).toContain("when.at is missing");
    expect(wrong({ type: "window", from: "23:00", to: "07:00" })).toContain('{"type":"mute"}');
    expect(wrong({ type: "interval", every_min: 60, during: "always", from: "22:00", to: "02:00" })).toContain("two rules");
    expect(wrong({ type: "time", at: "07:00" }, { type: "alarm" }, { type: "once", date: "2027-02-30" })).toContain("repeat.date must be a real date");
  });
});

describe("input", () => {
  it("cleans titles and messages", () => {
    expect(checkTitle("  Pay\n rent \u202e")).toBe("Pay rent");
    expect(() => checkTitle(" ")).toThrow(Problem);
    expect(() => checkTitle("x".repeat(81))).toThrow(Problem);
    const parts = checkParts({ when: { type: "time", at: "07:00" }, how: { type: "notify", message: "  " }, repeat: { type: "daily" } });
    expect(parts.how).toEqual({ type: "notify" });
  });

  it("drops fields it doesn't know", () => {
    expect(checkRepeat({ type: "daily", colour: "red" })).toEqual({ type: "daily" });
  });
});

describe("local time", () => {
  it("goes both ways", () => {
    const instant = Date.parse("2026-12-14T07:12:00+05:30");
    expect(toLocal(instant, "Asia/Kolkata")).toBe("2026-12-14T07:12");
    expect(fromLocal("2026-12-14T07:12", "Asia/Kolkata")).toBe(instant);
  });

  it("moves a time that doesn't exist to the first instant after the gap", () => {
    expect(toLocal(fromLocal("2027-03-28T02:30", "Europe/Berlin"), "Europe/Berlin")).toBe("2027-03-28T03:00");
    // Clocks that jump at midnight.
    expect(toLocal(fromLocal("2026-09-06T00:00", "America/Santiago"), "America/Santiago")).toBe("2026-09-06T01:00");
  });

  it("takes the first of a time that occurs twice", () => {
    expect(new Date(fromLocal("2026-10-25T02:30", "Europe/Berlin")).toISOString()).toBe("2026-10-25T00:30:00.000Z");
  });

  it("knows the date of all-day events", () => {
    expect(calendarDate(Date.parse("2026-12-15T00:00Z"), "America/New_York")).toBe("2026-12-15");
    expect(calendarDate(Date.parse("2026-12-15T00:00+05:30"), "Asia/Kolkata")).toBe("2026-12-15");
  });

  it("writes durations", () => {
    expect([0, 1, 45, 60, 61, 90, 120, 125].map(duration)).toEqual(["0 minutes", "1 minute", "45 minutes", "1 hour", "1 hour 1 minute", "1 hour 30 minutes", "2 hours", "2 hours 5 minutes"]);
  });
});
