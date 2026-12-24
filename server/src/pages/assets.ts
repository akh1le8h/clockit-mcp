/** The few static files. They hold nothing private and may be cached. */

const STYLE = `
:root {
  --bg: #f5f6f8; --card: #fff; --accent: #e8590c; --button: #c2410c; --text: #16181b; --soft: #545a63; --line: #e2e5ea; --bad: #b42318;
}
* { box-sizing: border-box; }
html { -webkit-text-size-adjust: 100%; }
body {
  margin: 0; min-height: 100vh; background: var(--bg); color: var(--text);
  font: 16px/1.5 Manrope, system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
}
header, main, footer { max-width: 560px; margin: 0 auto; padding: 0 16px; }
header { padding-top: 24px; padding-bottom: 8px; }
footer { padding-top: 16px; padding-bottom: 32px; font-size: 14px; }
footer a { color: var(--soft); }
.brand { display: inline-flex; align-items: center; gap: 10px; font-weight: 700; font-size: 18px; color: var(--text); text-decoration: none; }
h1 { font-size: 28px; line-height: 1.2; letter-spacing: -.02em; margin: 16px 0; }
h2 { font-size: 18px; line-height: 1.3; margin: 0 0 4px; }
h3 { font-size: 16px; margin: 16px 0 4px; }
p { margin: 0 0 12px; overflow-wrap: anywhere; }
ul { margin: 0 0 12px; padding-left: 20px; }
a { color: var(--button); }
.soft { color: var(--soft); }
.small { font-size: 14px; }
.card { background: var(--card); border: 1px solid var(--line); border-radius: 20px; padding: 20px; margin: 0 0 16px; }
.card > :last-child { margin-bottom: 0; }
label { display: block; font-weight: 600; margin: 0 0 6px; }
input[type=password], input[type=text] {
  width: 100%; height: 48px; padding: 0 14px; font: inherit; color: inherit;
  background: var(--card); border: 1px solid #8b919b; border-radius: 12px; margin: 0 0 12px;
}
button, .button {
  display: inline-flex; align-items: center; justify-content: center; min-height: 48px; padding: 0 20px;
  font: inherit; font-weight: 600; color: #fff; background: var(--button); border: 1px solid var(--button); border-radius: 24px;
  cursor: pointer; text-decoration: none;
}
button.quiet, .button.quiet { color: var(--text); background: var(--card); border-color: #8b919b; }
button.danger { color: var(--bad); background: var(--card); border-color: var(--bad); }
button.little { min-height: 40px; padding: 0 14px; font-size: 14px; }
:focus-visible { outline: 3px solid var(--accent); outline-offset: 2px; }
.row { display: flex; gap: 12px; align-items: center; justify-content: space-between; padding: 12px 0; border-top: 1px solid var(--line); }
.row:first-of-type { border-top: 0; }
.row > div { min-width: 0; overflow-wrap: anywhere; }
.row form { flex: none; }
.buttons { display: flex; flex-wrap: wrap; gap: 12px; }
.qr { display: block; width: 240px; max-width: 100%; margin: 12px auto; }
.qr svg { display: block; width: 100%; height: auto; }
.code { font-size: 44px; line-height: 1.2; font-weight: 700; letter-spacing: .12em; text-align: center; margin: 0 0 4px; font-variant-numeric: tabular-nums; }
.center { text-align: center; }
.copy {
  display: block; width: 100%; padding: 12px 14px; margin: 0 0 12px; background: var(--bg); border: 1px solid var(--line); border-radius: 12px;
  font: 14px/1.5 ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; overflow-wrap: anywhere; user-select: all; white-space: pre-wrap;
}
.note { border-left: 4px solid var(--accent); padding: 4px 0 4px 12px; margin: 0 0 12px; }
.error { border-left: 4px solid var(--bad); padding: 4px 0 4px 12px; margin: 0 0 12px; color: var(--bad); font-weight: 600; }
summary { cursor: pointer; font-weight: 600; min-height: 44px; display: flex; align-items: center; color: var(--button); }
details > :last-child { margin-bottom: 0; }
[hidden] { display: none !important; }
`;

const SETUP = `"use strict";
(() => {
  for (const button of document.querySelectorAll("button[data-copy]")) {
    button.hidden = false;
    button.addEventListener("click", async () => {
      const text = document.getElementById(button.dataset.copy).textContent;
      try {
        await navigator.clipboard.writeText(text);
        button.textContent = "Copied";
      } catch {
        button.textContent = "Select the text and copy it";
      }
    });
  }

  const pairing = document.getElementById("pairing");
  if (!pairing) return;
  const left = document.getElementById("time-left");
  const until = performance.now() + Number(pairing.dataset.seconds) * 1000;
  const over = (text) => {
    document.getElementById("pairing-code").hidden = true;
    const ended = document.getElementById("pairing-ended");
    ended.hidden = false;
    document.getElementById("pairing-ended-text").textContent = text;
  };
  const countdown = setInterval(() => {
    const seconds = Math.max(0, Math.round((until - performance.now()) / 1000));
    left.textContent = Math.floor(seconds / 60) + ":" + String(seconds % 60).padStart(2, "0");
  }, 1000);

  const look = async () => {
    try {
      const answer = await fetch("/setup/state", { headers: { accept: "application/json" } });
      if (answer.status === 401) return location.replace("/setup");
      if (answer.ok) {
        const state = await answer.json();
        if (state.phone !== null && state.phone !== pairing.dataset.phone) return location.replace("/setup");
        if (state.pairing !== pairing.dataset.id) {
          clearInterval(countdown);
          return over(performance.now() >= until ? "This code has expired." : "This code no longer works.");
        }
      }
    } catch {}
    setTimeout(look, document.hidden ? 10000 : 2500);
  };
  setTimeout(look, 2500);
})();
`;

const ICON = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32"><rect width="32" height="32" rx="9" fill="#e8590c"/><circle cx="16" cy="16" r="9" fill="none" stroke="#fff" stroke-width="2.5"/><path d="M16 11v5.5l3.5 2" fill="none" stroke="#fff" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"/></svg>`;

const file = (type: string, text: string) => () =>
  new Response(text, {
    headers: {
      "content-type": type,
      "cache-control": "public, max-age=3600",
      "x-content-type-options": "nosniff",
      "content-security-policy": "default-src 'none'",
      "cross-origin-resource-policy": "same-origin",
    },
  });

export const ASSETS: Record<string, () => Response> = {
  "/style.css": file("text/css; charset=utf-8", STYLE),
  "/setup.js": file("text/javascript; charset=utf-8", SETUP),
  "/icon.svg": file("image/svg+xml", ICON),
  "/robots.txt": file("text/plain; charset=utf-8", "User-agent: *\nDisallow: /\n"),
};
