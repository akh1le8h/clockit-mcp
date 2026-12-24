import { renderSVG } from "uqr";
import { PASSWORD_RULES } from "../auth/password.ts";
import type { Device } from "../devices.ts";
import type { NewPairing } from "../pairing.ts";
import { HOUR, MINUTE, type Problem } from "../util.ts";
import { type Html, html, page, SOURCE, trusted } from "./layout.ts";

const SCRIPT_URL = `${SOURCE}/blob/main/laptop/clockit_laptop.py`;

function ago(at: number, now: number): string {
  const passed = now - at;
  if (passed < 2 * MINUTE) return "just now";
  if (passed < HOUR) return `${Math.floor(passed / MINUTE)} minutes ago`;
  if (passed < 48 * HOUR) return `${Math.max(1, Math.round(passed / HOUR))} ${Math.round(passed / HOUR) <= 1 ? "hour" : "hours"} ago`;
  return `${Math.round(passed / (24 * HOUR))} days ago`;
}

const seenText = (at: number | null, now: number) => (at === null ? "Not seen yet" : `Last seen ${ago(at, now)}`);

export function signInOffPage(): Response {
  return page({
    title: "Setup · ClockIt",
    status: 503,
    body: html`
<h1>Sign-in is off</h1>
<section class="card">
  <p>This server needs an owner password before anyone can sign in. It is missing or too weak.</p>
  <p>A good one has:</p>
  <ul>${PASSWORD_RULES.map((rule) => html`<li>${rule}</li>`)}</ul>
  <p>Four or five random words work well. Keep it in your password manager.</p>
  <h3>How to set it</h3>
  <p>In the Cloudflare dashboard, open this Worker, then Settings, then Variables and Secrets. Add a secret named <strong>OWNER_PASSWORD</strong> and deploy.</p>
  <p>Or, in the <code>server</code> folder on your computer:</p>
  <code class="copy">npx wrangler secret put OWNER_PASSWORD</code>
  <p class="soft small">Then load this page again.</p>
</section>`,
  });
}

export function signInPage(form: string, cookies: string[], error?: Problem): Response {
  return page({
    title: "Setup · ClockIt",
    status: error?.status ?? 200,
    retryAfter: error?.retryAfter,
    cookies,
    body: html`
<h1>Setup</h1>
<section class="card">
  <form method="post" action="/setup/sign-in">
    <input type="hidden" name="form" value="${form}">
    <label for="password">Owner password</label>
    ${error && html`<p class="error" id="problem" role="alert">${error.message}${error.code === "locked" && " A browser you have signed in with before can still sign in."}</p>`}
    <input type="password" id="password" name="password" autocomplete="current-password" autofocus${error && html` aria-invalid="true" aria-describedby="problem"`}>
    <button>Sign in</button>
  </form>
</section>
<p class="soft small">It is the OWNER_PASSWORD you chose when you set up this server.</p>`,
  });
}

export interface SetupView {
  origin: string;
  now: number;
  form: string;
  phone: Device | null;
  phoneConnected: boolean;
  pairing: NewPairing | null;
  laptops: Device[];
  /** Shown once, right after it was made. */
  laptopKey: { name: string; key: string } | null;
  agents: { id: string; name: string; last_used: number | null }[];
  error?: Problem | undefined;
}

export function setupPage(view: SetupView): Response {
  const { origin, now, phone, pairing, laptops, laptopKey, agents, error } = view;
  const token = html`<input type="hidden" name="form" value="${view.form}">`;
  const post = (action: string, button: Html, inside: Html | null = null) =>
    html`<form method="post" action="/setup/${action}">${token}${inside}${button}</form>`;
  const id = (value: string) => html`<input type="hidden" name="id" value="${value}">`;

  const pairingCard = pairing && html`
  <div id="pairing" data-id="${pairing.id}" data-seconds="${pairing.seconds}" data-phone="${phone?.id ?? ""}">
    <div id="pairing-code">
      <p>Open ClockIt on your phone and scan this:</p>
      <div class="qr" role="img" aria-label="QR code for pairing. The code below does the same.">${trusted(renderSVG(pairing.link, { border: 2, ecc: "M" }))}</div>
      <p class="center">Or type this address and code in the app:</p>
      <code class="copy">${origin}</code>
      <p class="code" aria-label="Pairing code ${[...pairing.code].join(" ")}">${pairing.code.slice(0, 3)} ${pairing.code.slice(3)}</p>
      <p class="center soft">Works once, for <span id="time-left">10:00</span> minutes.</p>
      ${phone && html`<p class="note">Pairing replaces ${phone.name}.</p>`}
      <p class="center soft small" role="status">Waiting for your phone. This page notices by itself.</p>
    </div>
    <div id="pairing-ended" hidden role="status">
      <p id="pairing-ended-text">This code has expired.</p>
      ${post("pair", html`<button>Show a new code</button>`)}
    </div>
  </div>`;

  const phoneCard = html`
<section class="card" aria-labelledby="phone">
  <h2 id="phone">Phone</h2>
  ${phone && html`
  <div class="row">
    <div><strong>${phone.name}</strong><br><span class="soft small">${view.phoneConnected ? "Connected" : seenText(phone.last_seen, now)}${phone.app && ` · app ${phone.app}`}</span></div>
    ${post("remove-device", html`<button class="quiet little" aria-label="Remove ${phone.name}">Remove</button>`, id(phone.id))}
  </div>`}
  ${pairingCard}
  ${phone && !pairing && html`
  <details>
    <summary>Pair another phone</summary>
    <p>ClockIt works with one phone at a time. A new phone replaces ${phone.name}, which keeps ringing the alarms it already has but gets no more changes.</p>
    ${post("pair", html`<button>Show a pairing code</button>`)}
  </details>`}
</section>`;

  const agentCard = html`
<section class="card" aria-labelledby="agent">
  <h2 id="agent">Your agent</h2>
  <p>Add ClockIt to your agent as a custom connector (a remote MCP server) with this address:</p>
  <code class="copy" id="mcp-url">${origin}/mcp</code>
  <p><button type="button" class="quiet little" data-copy="mcp-url" hidden>Copy address</button></p>
  <p class="soft small">Your agent then opens a page here, where you allow it with your owner password.</p>
  ${agents.length > 0 && html`
  <h3>Connected</h3>
  ${agents.map((agent) => html`
  <div class="row">
    <div><strong>${agent.name}</strong><br><span class="soft small">Last used ${ago(agent.last_used ?? now, now)}</span></div>
    ${post("sign-out-agent", html`<button class="quiet little" aria-label="Sign out ${agent.name}">Sign out</button>`, id(agent.id))}
  </div>`)}
  ${post("sign-out-agents", html`<button class="quiet">Sign out all agents</button>`)}`}
</section>`;

  const laptopCard = html`
<section class="card" aria-labelledby="laptops">
  <h2 id="laptops">Laptops</h2>
  <p>So that ClockIt knows you're still up when you put the phone away. It only learns when the laptop is in use, never what you do.</p>
  ${laptopKey && html`
  <div class="note">
    <p><strong>${laptopKey.name} is added.</strong> Download <a href="${SCRIPT_URL}" rel="noreferrer" target="_blank">clockit_laptop.py</a> and run this in the same folder:</p>
    <code class="copy" id="laptop-command">python3 clockit_laptop.py --server ${origin} --key ${laptopKey.key} --install</code>
    <p><button type="button" class="quiet little" data-copy="laptop-command" hidden>Copy command</button></p>
    <p class="small">The key in it is shown only once. Treat it like a password.</p>
  </div>`}
  ${laptops.map((laptop) => html`
  <div class="row">
    <div><strong>${laptop.name}</strong><br><span class="soft small">${seenText(laptop.last_seen, now)}</span></div>
    ${post("remove-device", html`<button class="quiet little" aria-label="Remove ${laptop.name}">Remove</button>`, id(laptop.id))}
  </div>`)}
  ${laptops.length < 5
    ? post("add-laptop", html`<button class="quiet">Add a laptop</button>`, html`<label for="laptop-name">Name</label><input type="text" id="laptop-name" name="name" maxlength="40" placeholder="My laptop" autocomplete="off">`)
    : html`<p class="soft">Five laptops are the most. Remove one to add another.</p>`}
</section>`;

  return page({
    title: "Setup · ClockIt",
    status: error?.status ?? 200,
    script: true,
    body: html`
<h1>Setup</h1>
${error && html`<p class="error" role="alert">${error.message}</p>`}
${phoneCard}
${agentCard}
${laptopCard}
<section class="card" aria-labelledby="remove">
  <h2 id="remove">Remove everything</h2>
  <details>
    <summary>Sign out all agents, the phone and all laptops</summary>
    <p>This works at once. The phone keeps ringing the alarms it already has until you delete them there. Your rules and history stay on this server for the next phone.</p>
    ${post("remove-everything", html`<button class="danger">Remove everything</button>`)}
  </details>
</section>
${post("sign-out", html`<button class="quiet">Sign out of setup</button>`)}`,
  });
}
