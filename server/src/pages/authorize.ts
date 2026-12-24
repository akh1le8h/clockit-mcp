import type { Problem } from "../util.ts";
import { html, page } from "./layout.ts";

/** The page where the owner lets an agent in, and plain message pages. */

export interface Approval {
  name: string;
  host: string;
  local: boolean;
  fields: [string, string][];
  cookie: string;
  error?: Problem | undefined;
}

export function authorizePage({ name, host, local, fields, cookie, error }: Approval): Response {
  return page({
    title: "Connect your agent · ClockIt",
    status: error?.status ?? 200,
    retryAfter: error?.retryAfter,
    cookies: [cookie],
    // The answer to this form is a redirect to the app. Browsers hold redirects after a form to form-action too.
    formAction: "'self' https: http://localhost:* http://127.0.0.1:*",
    body: html`
<h1>Connect your agent</h1>
<section class="card">
  <p><strong>${name}</strong> wants to use your ClockIt.</p>
  <p>You will be sent back to <strong>${host}</strong>${local && " (an app on this device)"}.</p>
  <p class="note">Anyone can give an app any name. Go on only if you just started this yourself and you know that address.</p>
  <p>It will be able to:</p>
  <ul>
    <li>see and change your alarms and reminders</li>
    <li>see your screen time, laptop use, calendar and routine</li>
  </ul>
  <p class="soft small">You can sign it out at any time at /setup.</p>
</section>
<section class="card">
  <form method="post" action="/oauth/authorize">
    ${fields.map(([key, value]) => html`<input type="hidden" name="${key}" value="${value}">`)}
    <label for="password">Owner password</label>
    ${error && html`<p class="error" id="problem" role="alert">${error.message}</p>`}
    <input type="password" id="password" name="password" autocomplete="current-password" autofocus${error && html` aria-invalid="true" aria-describedby="problem"`}>
    <div class="buttons">
      <button name="answer" value="allow">Allow</button>
      <button name="answer" value="cancel" class="quiet">Cancel</button>
    </div>
  </form>
</section>`,
  });
}

export function messagePage(title: string, text: string, status: number, link?: { href: string; text: string }): Response {
  return page({
    title: `${title} · ClockIt`,
    status,
    body: html`<h1>${title}</h1><section class="card"><p>${text}</p>${link && html`<p><a class="button" href="${link.href}">${link.text}</a></p>`}</section>`,
  });
}

export function homePage(): Response {
  return page({
    title: "ClockIt",
    body: html`
<h1>This is a ClockIt server</h1>
<section class="card">
  <p>It connects one person's phone with their agent, for alarms, reminders, screen time and routine.</p>
  <p><a class="button" href="/setup">Open setup</a></p>
  <p class="soft small">Setup needs the owner password.</p>
</section>`,
  });
}
