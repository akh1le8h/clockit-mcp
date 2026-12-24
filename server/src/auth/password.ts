import { sha256, same } from "../util.ts";

/** docs/PROTOCOL.md, Sign-in: what counts as a good enough owner password. */

export const PASSWORD_RULES = [
  "at least 12 characters",
  "at least 6 different characters",
  'more than common password words, so not "mysecretpassword" or "welcome2026"',
  'not just a short name with a date or simple numbers, like "tom-12-05-1990"',
  'not a simple sequence or repetition, like "abcdefabcdef"',
  'without the word "clockit"',
];

/** Words that common passwords are built from. "P@ssw0rd2026!" is still "password", and "mysecretpassword" is three of these. */
const COMMON = new Set(
  (
    "password passwords passwort passphrase pass passw word owner secret example placeholder test testing admin administrator root toor " +
    "user username guest default login signin account access private secure security safe strong change let welcome hello world home back " +
    "love loves lovely sunshine princess monkey dragon football baseball basketball superman batman spiderman starwars pokemon master " +
    "shadow michael jennifer jordan hunter ashley charlie daniel jessica trust whatever freedom ninja mustang computer internet samsung " +
    "google android cloudflare worker workers alarm alarmclock reminder qwerty qwertz azerty qwertyuiop asdfghjkl zxcvbnm qazwsx " +
    "qazwsxedc nothing blink fuckyou flower cookie cheese summer winter spring autumn correcthorsebatterystaple " +
    "january february march april may june july august september october november december " +
    "monday tuesday wednesday thursday friday saturday sunday"
  ).split(" "),
);
/** What people put between them, and what is left of "25th". */
const FILLERS = "a an and for i in is it its me my new no not now of one our so super the this to top very you your st nd rd th abc abcd asdf".split(" ");
const PIECES = new Set([...COMMON, ...FILLERS]);
const LONGEST = Math.max(...[...PIECES].map((word) => word.length));

const ROWS = ["abcdefghijklmnopqrstuvwxyz", "01234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm", "qwertzuiop", "azertyuiop", "1qaz2wsx3edc4rfv5tgb6yhn7ujm"];

function follows(a: string, b: string): boolean {
  return a === b || ROWS.some((row) => row.includes(a + b) || row.includes(b + a));
}

const unleet = (text: string) =>
  text.replace(/[@4]/g, "a").replace(/3/g, "e").replace(/[1!|]/g, "i").replace(/0/g, "o").replace(/[$5]/g, "s").replace(/7/g, "t");

/** Common words and nothing else. */
function isCommon(text: string): boolean {
  // A few letters among many digits are fillers only by chance.
  if (text.length < 5) return COMMON.has(text);
  /** Whether the text can be cut into common words up to each place. */
  const upTo = [true];
  for (let end = 1; end <= text.length; end++) {
    upTo[end] = false;
    for (let from = Math.max(0, end - LONGEST); from < end && !upTo[end]; from++) upTo[end] = upTo[from]! && PIECES.has(text.slice(from, end));
  }
  return upTo[text.length]!;
}

const repeats = (chars: string[]) => chars.some((_, index) => index > 0 && index <= chars.length / 2 && chars.every((char, at) => char === chars[at % index]));

/** How many of the steps from one character to the next stay the same or go to a neighbour in the alphabet or on the keyboard. */
const smoothness = (chars: string[]) => chars.slice(1).filter((char, index) => follows(chars[index]!, char)).length / (chars.length - 1);

/** A year or two, perhaps with a day and a month, or a sequence, or a repetition. */
function isPredictable(digits: string): boolean {
  const rest = digits.replace(/(19|20)\d\d/g, "");
  return (rest !== digits && rest.length <= 4) || repeats([...digits]) || smoothness([...digits]) >= 0.7;
}

export function isStrong(password: string): boolean {
  const lower = password.normalize("NFKC").toLowerCase();
  const chars = [...lower];
  if ([...password].length < 12 || password.length > 1000) return false;
  if (new Set(chars).size < 6) return false;

  const letters = (text: string) => text.replace(/[^\p{L}]/gu, "");
  const forms = [letters(lower), letters(unleet(lower)), letters(unleet(lower.replace(/^[^\p{L}]+|[^\p{L}]+$/gu, "")))];
  if (forms.some((form) => /c[li]o[ck]+[il]t/.test(form))) return false;
  if (forms.some(isCommon)) return false;

  // A short name with a birthday. The digits have to be most of it, or random passwords would be refused too.
  const digits = lower.replace(/\D/g, "");
  if ([...letters(lower)].length < 5 && digits.length >= chars.length / 2 && isPredictable(digits)) return false;

  return !repeats(chars) && smoothness(chars) < 0.7;
}

/** Hashing first makes both sides the same length, so the comparison takes the same time whatever was typed. */
export async function matches(typed: string, password: string): Promise<boolean> {
  const [a, b] = await Promise.all([sha256(typed.normalize("NFC")), sha256(password.normalize("NFC"))]);
  return same(a, b);
}

/** Tells a changed password from the same one, without keeping the password. Slow on purpose. */
export async function fingerprint(password: string, salt: string): Promise<string> {
  const encoder = new TextEncoder();
  const key = await crypto.subtle.importKey("raw", encoder.encode(password), "PBKDF2", false, ["deriveBits"]);
  const bits = await crypto.subtle.deriveBits({ name: "PBKDF2", hash: "SHA-256", salt: encoder.encode(salt), iterations: 100_000 }, key, 256);
  return btoa(String.fromCharCode(...new Uint8Array(bits)));
}
