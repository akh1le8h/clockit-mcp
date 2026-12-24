import { env } from "cloudflare:workers";
import { describe, expect, it } from "vitest";
import { isStrong } from "../src/auth/password.ts";

describe("password strength", () => {
  it.each([
    env.OWNER_PASSWORD,
    "gravel-tulip-orbit-lantern",
    "x7#Kq!v2mZp9",
    "vier fluffy Katzen im Schnee",
    "ünïcödé wörds äre fine",
  ])("takes %s", (password) => expect(isStrong(password)).toBe(true));

  it.each([
    ["", "empty"],
    ["short-one-9", "11 characters"],
    ["aabbaabbccaabb", "few different characters"],
    ["my clockit password", "contains clockit"],
    ["C1ockIt-gravel-tulip", "clockit in disguise"],
    ["Password1234!", "common"],
    ["P@ssw0rd!2026", "common in disguise"],
    ["changeme-1234", "placeholder"],
    ["correct horse battery staple", "famous"],
    ["iloveyou2026!!", "common"],
    ["welcomeadmin99", "two common words"],
    ["abcdefghijkl", "alphabet"],
    ["123456789012345", "digits"],
    ["qwertyuiop12", "keyboard row"],
    ["lkjhgfdsa987654", "backwards"],
    ["abc123abc123", "repeated"],
    ["hunter7hunter7", "repeated"],
  ])("refuses %s (%s)", (password) => expect(isStrong(password)).toBe(false));
});
