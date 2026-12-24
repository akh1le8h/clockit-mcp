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
    "correct monkey gravel lantern",
    "mypasswordisgravel",
    "summer-tulip-piano-2026",
    "tom-gravel-1990",
    "8391-4720-5561-9038",
    "7f3a9c01e5b84d26",
    "9_2$%&4@x7#K!",
    "bOw6Yz0nq5dVhJr3TtXk1mCeUuGs8LfA",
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
    ["mypasswordis1", "common words"],
    ["thisismypassword", "common words"],
    ["This is my p@ssw0rd!", "common words in disguise"],
    ["supersecret1", "common words"],
    ["december25th", "a date"],
    ["Let-Me-In-Now-2026", "common words"],
    ["WelcomeHomeAdmin", "three common words"],
    ["tom-12-05-1990", "a name and a birthday"],
    ["joe20252026!", "a name and years"],
    ["bob:987654321", "a name and a sequence"],
  ])("refuses %s (%s)", (password) => expect(isStrong(password)).toBe(false));
});
