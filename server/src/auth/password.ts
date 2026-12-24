import { sha256, same } from "../util.ts";

/** docs/PROTOCOL.md, Sign-in: what counts as a good enough owner password. */

export const PASSWORD_RULES = [
  "at least 12 characters",
  "at least 6 different characters",
  "not a common password",
  'not a simple sequence or repetition, like "abcdefabcdef"',
  'without the word "clockit"',
];

/** Words that common passwords are built from. "P@ssw0rd2026!" is still "password". */
const COMMON = new Set(
  (
    "password passwords passwort passphrase pass passw mypassword thepassword yourpassword ownerpassword owner secret mysecret topsecret " +
    "changeme changethis changeit placeholder example examplepassword test testing testpassword admin administrator adminadmin root toor " +
    "user username guest default login signin letmein letmeinnow welcome welcomehome welcomeback hello helloworld iloveyou iloveyousomuch " +
    "loveyou lovely sunshine princess monkey dragon football baseball basketball superman batman spiderman starwars pokemon master " +
    "shadow michael jennifer jordan hunter ashley charlie daniel jessica trustno trustnoone whatever freedom ninja mustang access " +
    "computer internet samsung google android cloudflare worker workers alarm alarmclock reminder qwerty qwertz azerty qwertyuiop " +
    "asdfghjkl zxcvbnm qazwsx qazwsxedc nothing blink fuckyou flower cookie cheese summer winter spring autumn january december " +
    "correcthorsebatterystaple"
  ).split(" "),
);

const ROWS = ["abcdefghijklmnopqrstuvwxyz", "01234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm", "qwertzuiop", "azertyuiop", "1qaz2wsx3edc4rfv5tgb6yhn7ujm"];

function follows(a: string, b: string): boolean {
  return a === b || ROWS.some((row) => row.includes(a + b) || row.includes(b + a));
}

const unleet = (text: string) =>
  text.replace(/[@4]/g, "a").replace(/3/g, "e").replace(/[1!|]/g, "i").replace(/0/g, "o").replace(/[$5]/g, "s").replace(/7/g, "t");

/** One common word, or two of them stuck together. */
function isCommon(text: string): boolean {
  if (COMMON.has(text)) return true;
  for (let at = 1; at < text.length; at++) {
    if (COMMON.has(text.slice(0, at)) && COMMON.has(text.slice(at))) return true;
  }
  return false;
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

  // The same piece again and again.
  for (let size = 1; size <= chars.length / 2; size++) {
    if (chars.every((char, index) => char === chars[index % size])) return false;
  }
  // Mostly neighbours in the alphabet or on the keyboard, or the same character.
  const steps = chars.slice(1).filter((char, index) => follows(chars[index]!, char)).length;
  return steps / (chars.length - 1) < 0.7;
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
