/** HTML that is safe by construction, and the headers every page has. */

class Html {
  readonly text: string;
  constructor(text: string) {
    this.text = text;
  }
}
export type { Html };

type Part = Html | string | number | false | null | undefined | Part[];

const ESCAPES: Record<string, string> = { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" };

function render(part: Part): string {
  if (part instanceof Html) return part.text;
  if (Array.isArray(part)) return part.map(render).join("");
  if (part === false || part === null || part === undefined) return "";
  return String(part).replace(/[&<>"']/g, (char) => ESCAPES[char]!);
}

/** Everything put into the template is escaped, unless it is itself Html. */
export const html = (strings: TemplateStringsArray, ...parts: Part[]): Html =>
  new Html(strings.reduce((all, text, index) => all + render(parts[index - 1]) + text));

/** Only for markup made by our own code, such as the QR code. */
export const trusted = (text: string): Html => new Html(text);

/**
 * Sent with every page. The referrer policy is same-origin and not no-referrer, because with the latter browsers
 * send "Origin: null" with form posts, and the origin check would fail. Other sites see no referrer either way.
 */
export function pageHeaders(formAction = "'self'"): Record<string, string> {
  return {
    "content-type": "text/html; charset=utf-8",
    "content-security-policy":
      "default-src 'none'; style-src 'self'; script-src 'self'; connect-src 'self'; img-src 'self'; " +
      `form-action ${formAction}; base-uri 'none'; frame-ancestors 'none'`,
    "x-frame-options": "DENY",
    "x-content-type-options": "nosniff",
    "referrer-policy": "same-origin",
    "cache-control": "no-store",
    "cross-origin-opener-policy": "same-origin",
    "cross-origin-resource-policy": "same-origin",
    "permissions-policy": "camera=(), microphone=(), geolocation=()",
    "strict-transport-security": "max-age=31536000",
    "x-robots-tag": "noindex, nofollow",
  };
}

export const SOURCE = "https://github.com/akh1le8h/clockit-mcp";

export interface Page {
  title: string;
  body: Html;
  status?: number;
  script?: boolean;
  cookies?: string[];
  formAction?: string;
  retryAfter?: number | undefined;
}

export function page({ title, body, status = 200, script = false, cookies = [], formAction, retryAfter }: Page): Response {
  const document = html`<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="light">
<title>${title}</title>
<link rel="stylesheet" href="/style.css">
<link rel="icon" href="/icon.svg" type="image/svg+xml">
${script && html`<script src="/setup.js" defer></script>`}
</head>
<body>
<header><a class="brand" href="/"><img src="/icon.svg" alt="" width="28" height="28">ClockIt</a></header>
<main>${body}</main>
<footer><a href="${SOURCE}" rel="noreferrer">Source code</a></footer>
</body>
</html>`;
  const headers = new Headers(pageHeaders(formAction));
  for (const cookie of cookies) headers.append("set-cookie", cookie);
  if (retryAfter) headers.set("retry-after", String(retryAfter));
  return new Response(document.text, { status, headers });
}

/** 303, so that the browser never sends a form again to the next address. */
export function redirect(to: string, cookies: string[] = []): Response {
  const headers = new Headers({ ...pageHeaders(), location: to });
  headers.delete("content-type");
  for (const cookie of cookies) headers.append("set-cookie", cookie);
  return new Response(null, { status: 303, headers });
}
