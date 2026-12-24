import { z } from "zod";
import type { Hub } from "./hub.ts";
import { parse } from "./rules.ts";
import { isClock } from "./time.ts";

export interface Settings {
  calendar_check: string | null;
  daily_summary: boolean;
  sync_problems: boolean;
  weekly_report: boolean;
}

const DEFAULTS: Settings = { calendar_check: "22:00", daily_summary: true, sync_problems: true, weekly_report: false };

export const SettingsInput = z.object({
  calendar_check: z
    .string()
    .refine(isClock, "must be a 24-hour clock time like 22:00")
    .nullable()
    .optional()
    .describe("When the phone reads the calendar every evening, HH:MM. null turns this off"),
  daily_summary: z.boolean().optional().describe("A notification each day with screen time and routine"),
  sync_problems: z.boolean().optional().describe("A notification when the phone couldn't reach this server for long"),
  weekly_report: z.boolean().optional().describe("A notification each week with the week's statistics"),
});

export const settingsOf = (hub: Hub): Settings => ({ ...DEFAULTS, ...hub.db.get<Partial<Settings>>("settings") });

export function changeSettings(hub: Hub, input: unknown): Settings {
  const changes = parse(SettingsInput, input);
  const before = settingsOf(hub);
  const given = Object.fromEntries(Object.entries(changes).filter(([, value]) => value !== undefined));
  const settings = { ...before, ...given };
  if (JSON.stringify(settings) !== JSON.stringify(before)) hub.db.set("settings", settings);
  return settings;
}
