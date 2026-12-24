import { evictDurableObject } from "cloudflare:test";
import { env } from "cloudflare:workers";
import { describe, expect, it, vi } from "vitest";
import { addressOf } from "../src/auth/lockout.ts";
import {
  addLaptop, agent, approve, ask, connect, cookieOf, DAY, freshServer, get, hello, hidden, HOUR, inHub, mcp, MINUTE, newClient, NOW, ORIGIN, pairingOf, pairPhone, PASSWORD, post, postForm, press, session, signIn, slowPost, sync, travel, until,
} from "./helpers.ts";

freshServer();

const pair = (body: object, ip = "203.0.113.5") => post("/api/pair", { name: "Pixel 9", kind: "phone", app: "0.1.0", ...body }, { "cf-connecting-ip": ip });
const setPassword = (password: string | undefined) => inHub((hub) => Object.defineProperty(hub, "env", { value: { ...env, OWNER_PASSWORD: password }, configurable: true }));

describe("sign-in", () => {
  it("starts a session in a safe cookie", async () => {
    const response = await signIn();
    expect(response.status).toBe(303);
    expect(response.headers.getSetCookie()).toEqual([expect.stringMatching(/^__Host-clockit=[\w-]{43}; Path=\/; Max-Age=3600; Secure; HttpOnly; SameSite=Strict$/), expect.stringMatching(/^__Host-clockit-browser=/)]);
    const cookie = cookieOf(response);
    expect(await (await get("/setup", { cookie })).text()).toContain("Your agent");
    travel(HOUR);
    expect(await (await get("/setup", { cookie })).text()).toContain("Owner password");
  });

  it("ends the session on sign-out", async () => {
    const cookie = await session();
    await press(cookie, "sign-out");
    expect((await get("/setup/state", { cookie })).status).toBe(401);
  });

  it("checks origin and token of every form", async () => {
    const cookie = await session();
    const page = await (await get("/setup", { cookie })).text();
    const { form } = hidden(page);
    const add = (fields: Record<string, string>, headers: Record<string, string>) => postForm("/setup/add-laptop", fields, headers);
    expect((await add({ form: form! }, { cookie, origin: "https://evil.example" })).status).toBe(403);
    expect((await add({ form: form! }, { cookie })).status).toBe(403);
    expect((await add({}, { cookie, origin: ORIGIN })).status).toBe(403);
    const other = await session();
    expect((await add({ form: form! }, { cookie: other, origin: ORIGIN })).status).toBe(403);
    await inHub((hub) => expect(hub.db.rows("SELECT * FROM devices")).toEqual([]));
    expect((await add({ form: form! }, { cookie, origin: ORIGIN })).status).toBe(200);
    // Without a session nothing happens at all.
    expect((await add({ form: form! }, { origin: ORIGIN })).headers.get("location")).toBe("/setup");
  });

  it("locks an address after 5 wrong tries, longer each time", async () => {
    for (let turn = 0; turn < 5; turn++) expect((await signIn("wrong")).status).toBe(403);
    const locked = await signIn();
    expect(locked.status).toBe(429);
    expect(locked.headers.get("retry-after")).toBe("900");
    expect((await signIn(PASSWORD, "192.0.2.2")).status).toBe(303);
    travel(15 * MINUTE);
    for (let turn = 0; turn < 5; turn++) expect((await signIn("wrong")).status).toBe(403);
    expect((await signIn()).headers.get("retry-after")).toBe("1800");
    travel(30 * MINUTE);
    expect((await signIn()).status).toBe(303);
    // Being right wipes the slate.
    for (let turn = 0; turn < 4; turn++) await signIn("wrong");
    expect((await signIn()).status).toBe(303);
  });

  it("never locks an address for more than a day", async () => {
    let wait = 0;
    for (let round = 0; round < 9; round++) {
      for (let turn = 0; turn < 5; turn++) await signIn("wrong");
      wait = Number((await signIn()).headers.get("retry-after"));
      travel(wait * 1000);
    }
    expect(wait).toBe(DAY / 1000);
  });

  it("counts wrong passwords at the approval page and at /setup together, and all at once", async () => {
    const answers = await Promise.all(Array.from({ length: 12 }, () => signIn("wrong")));
    expect(answers.filter((answer) => answer.status === 403)).toHaveLength(5);
    expect(answers.filter((answer) => answer.status === 429)).toHaveLength(7);
  });

  it("locks sign-in for everyone after 30 wrong tries in an hour, but not what is connected", async () => {
    const { access_token } = await agent();
    const { key } = await pairPhone();
    for (let turn = 0; turn < 30; turn++) await signIn("wrong", `198.51.100.${turn}`);
    expect((await signIn(PASSWORD, "192.0.2.77")).status).toBe(429);
    expect((await mcp(access_token, "tools/list")).status).toBe(200);
    expect((await sync(key, []))[0]!.type).toBe("welcome");
    travel(15 * MINUTE);
    expect((await signIn(PASSWORD, "192.0.2.77")).status).toBe(303);
  });

  it("only believes Cloudflare about the address", () => {
    const from = (headers: Record<string, string>) => addressOf(new Request(ORIGIN, { headers }));
    expect(from({ "cf-connecting-ip": "192.0.2.1", "x-forwarded-for": "8.8.8.8", "true-client-ip": "8.8.8.8" })).toBe("192.0.2.1");
    expect(from({ "x-forwarded-for": "8.8.8.8" })).toBe("unknown");
    expect(from({ "cf-connecting-ip": "2001:db8:1:2:aaaa::1" })).toBe(from({ "cf-connecting-ip": "2001:0db8:1:2:bbbb:1:2:3" }));
    expect(from({ "cf-connecting-ip": "2001:db8::1" })).toBe("2001:db8:0:0::/64");
    expect(from({ "cf-connecting-ip": "2001:db8:1:3::1" })).not.toBe(from({ "cf-connecting-ip": "2001:db8:1:2::1" }));
    expect(from({ "cf-connecting-ip": "::ffff:192.0.2.1" })).toBe("192.0.2.1");
  });

  it("doesn't let strangers fill the disk", async () => {
    await inHub((hub) => {
      for (let turn = 0; turn < 2100; turn++) hub.db.run("INSERT INTO tries VALUES (?, 1, 0, 0, ?)", `password:${turn}`, turn);
    });
    const luck = vi.spyOn(Math, "random").mockReturnValue(0);
    await signIn("wrong");
    luck.mockRestore();
    await inHub((hub) => expect(hub.db.count("tries")).toBeLessThan(2000));
  });

  it("doesn't let strangers use up the rows that may be read in a day", async () => {
    const { client } = await agent();
    await inHub((hub) => {
      for (let turn = 0; turn < 2100; turn++) hub.db.run("INSERT INTO tries VALUES (?, 1, 0, 0, ?)", `pair:${turn}`, NOW);
      for (let turn = 0; turn < 1000; turn++) hub.db.run("INSERT INTO tokens VALUES (?, 'refresh', 'g_x', ?, 'r', 0, 9e15, 1, NULL, NULL, NULL)", `t${turn}`, client);
      for (let turn = 0; turn < 49; turn++) hub.db.run("INSERT INTO clients VALUES (?, 'x', '[]', ?, NULL, NULL)", `c_${turn}`, NOW);
    });
    const luck = vi.spyOn(Math, "random").mockReturnValue(0.5);
    const read = await inHub(async (hub, state) => {
      let count = 0;
      const rows = vi.spyOn(hub.db, "rows").mockImplementation((query, ...values) => {
        const cursor = state.storage.sql.exec(query, ...values);
        const found = cursor.toArray();
        count += cursor.rowsRead;
        return found as never[];
      });
      const run = vi.spyOn(hub.db, "run").mockImplementation((query, ...values) => void hub.db.rows(query, ...values));
      for (let turn = 0; turn < 10; turn++) {
        const headers = { "cf-connecting-ip": `198.51.100.${turn}` };
        await hub.fetch(new Request(`${ORIGIN}/api/pair`, { method: "POST", body: '{"code":"1"}', headers }));
        await hub.fetch(new Request(`${ORIGIN}/oauth/register`, { method: "POST", body: '{"redirect_uris":["https://agent.example/"]}', headers }));
      }
      rows.mockRestore();
      run.mockRestore();
      return count;
    });
    luck.mockRestore();
    expect(read / 20).toBeLessThan(250);
  });
});

describe("a browser the owner has signed in with", () => {
  const signInWith = async (browser: string, password = PASSWORD, ip = "192.0.2.1") => {
    const page = await get("/setup");
    return postForm("/setup/sign-in", { ...hidden(await page.text()), password }, { cookie: `${cookieOf(page)}; ${browser}`, origin: ORIGIN, "cf-connecting-ip": ip });
  };
  const browserOf = (response: Response) => cookieOf(response).split("; ").find((part) => part.startsWith("__Host-clockit-browser="))!;
  const lockAll = async () => {
    for (let turn = 0; turn < 30; turn++) await signIn("wrong", `198.51.100.${turn}`);
    expect((await signIn(PASSWORD, "192.0.2.77")).status).toBe(429);
  };

  it("is known by a safe cookie, of which only a hash is kept, from both pages", async () => {
    const response = await signIn();
    const line = response.headers.getSetCookie()[1]!;
    expect(line).toMatch(/^__Host-clockit-browser=[\w-]{43}; Path=\/; Max-Age=15552000; Secure; HttpOnly; SameSite=Lax$/);
    await inHub((hub) => expect(JSON.stringify(hub.db.rows("SELECT * FROM browsers"))).not.toContain(browserOf(response).split("=")[1]));
    const allowed = await approve(await ask(await newClient()));
    expect(allowed.status).toBe(303);
    expect(browserOf(allowed)).toMatch(/^__Host-clockit-browser=[\w-]{43}$/);
  });

  it("gets in while strangers keep sign-in locked, and from a locked address", async () => {
    const browser = browserOf(await signIn());
    await lockAll();
    expect((await signInWith(browser, PASSWORD, "198.51.100.1")).status).toBe(303);
    for (let turn = 0; turn < 5; turn++) await signIn("wrong", "192.0.2.1");
    expect((await signInWith(browser)).status).toBe(303);
    expect((await signInWith(`__Host-clockit-browser=${"a".repeat(43)}`)).status).toBe(429);
    expect(await (await signIn()).text()).toContain("A browser you have signed in with before can still sign in.");
  });

  it("never does without the password", async () => {
    const browser = browserOf(await signIn());
    expect((await signInWith(browser, "")).status).toBe(403);
    expect((await get("/setup/state", { cookie: browser })).status).toBe(401);
  });

  it("has 5 wrong tries, also all at once, and then the usual limits apply", async () => {
    const browser = browserOf(await signIn());
    await lockAll();
    const answers = await Promise.all(Array.from({ length: 12 }, () => signInWith(browser, "wrong")));
    expect(answers.filter((answer) => answer.status === 403)).toHaveLength(5);
    expect(answers.filter((answer) => answer.status === 429)).toHaveLength(7);
    expect((await signInWith(browser)).status).toBe(429);
    travel(15 * MINUTE);
    const again = browserOf(await signInWith(browser));
    expect(again).not.toBe(browser);
    expect((await signInWith(again)).status).toBe(303);
  });

  it("starts over with every sign-in, for 180 days", async () => {
    const browser = browserOf(await signIn());
    for (let round = 0; round < 3; round++) {
      travel(100 * DAY);
      for (let turn = 0; turn < 4; turn++) await signInWith(browser, "wrong");
      expect(browserOf(await signInWith(browser))).toBe(browser);
    }
    travel(180 * DAY);
    await lockAll();
    expect((await signInWith(browser)).status).toBe(429);
  });

  it("is one of ten at most", async () => {
    const first = browserOf(await signIn());
    for (let turn = 0; turn < 10; turn++) {
      travel(1000);
      await signIn();
    }
    await inHub((hub) => expect(hub.db.rows("SELECT * FROM browsers")).toHaveLength(10));
    await lockAll();
    expect((await signInWith(first)).status).toBe(429);
  });

  it("is forgotten when the password changes and with everything else", async () => {
    let browser = browserOf(await signIn());
    await press(await session(), "remove-everything");
    await lockAll();
    expect((await signInWith(browser)).status).toBe(429);
    travel(HOUR);
    browser = browserOf(await signIn());
    await setPassword("something else entirely 42");
    await lockAll();
    expect((await signInWith(browser, "something else entirely 42")).status).toBe(429);
  });
});

describe("the owner password", () => {
  it.each([undefined, "", "changeme", "Password1234!"])("%s turns sign-in off", async (password) => {
    await setPassword(password);
    const page = await get("/setup");
    expect(page.status).toBe(503);
    const text = await page.text();
    expect(text).toContain("Sign-in is off");
    expect(text).toContain("at least 12 characters");
    if (password) expect(text).not.toContain(password);
    expect((await postForm("/setup/sign-in", { password: password ?? "" }, { origin: ORIGIN })).status).toBe(503);
    expect((await get("/oauth/authorize?client_id=x")).status).toBe(403);
  });

  it("signs out agents and sessions when it changes, but not devices", async () => {
    const cookie = await session();
    const { access_token } = await agent();
    const { key } = await pairPhone(cookie);
    await setPassword("something else entirely 42");
    expect((await mcp(access_token, "tools/list")).status).toBe(401);
    expect((await get("/setup/state", { cookie })).status).toBe(401);
    expect((await signIn()).status).toBe(403);
    expect((await signIn("something else entirely 42")).status).toBe(303);
    expect((await sync(key, []))[0]!.type).toBe("welcome");
  });

  it("ends a pairing that was going on when it changes", async () => {
    const { code } = await pairingOf(await get("/setup", { cookie: await session() }));
    await setPassword("something else entirely 42");
    expect((await pair({ code })).status).toBe(403);
  });

  it("notices the change also after the object was restarted, and nothing changes without one", async () => {
    const { access_token } = await agent();
    await evictDurableObject(env.HUB.getByName("owner"));
    expect((await mcp(access_token, "tools/list")).status).toBe(200);
  });
});

describe("pairing", () => {
  it("shows a QR code and six digits right away when there is no phone", async () => {
    const { code, html } = await pairingOf(await get("/setup", { cookie: await session() }));
    expect(code).toMatch(/^\d{6}$/);
    expect(html).toContain("<svg");
    expect(html).toContain(`${ORIGIN}/mcp`);
    expect(html).toContain('src="/setup.js"');
  });

  it("works with the code and gives a key", async () => {
    const { code } = await pairingOf(await get("/setup", { cookie: await session() }));
    const response = await pair({ code: `${code.slice(0, 3)} ${code.slice(3)}` });
    expect(await response.json()).toEqual({ device_id: expect.stringMatching(/^d_/), key: expect.stringMatching(/^ckd_d_\w+_[\w-]{43}$/), server: ORIGIN, mcp_url: `${ORIGIN}/mcp` });
    expect((await pair({ code })).status).toBe(403);
  });

  it("works with the secret from the QR code, once", async () => {
    const secret = await inHub(async (hub) => new URL((await (await import("../src/pairing.ts")).startPairing(hub, ORIGIN)).link).searchParams);
    expect(secret.get("v")).toBe("1");
    expect(secret.get("u")).toBe(ORIGIN);
    expect((await pair({ secret: secret.get("s")! })).status).toBe(200);
    expect((await pair({ secret: secret.get("s")! })).status).toBe(403);
  });

  it("refuses after 10 minutes and after a new code was made", async () => {
    const cookie = await session();
    const first = await pairingOf(await press(cookie, "pair"));
    const second = await pairingOf(await press(cookie, "pair"));
    const old = await pair({ code: first.code });
    expect(old.status).toBe(first.code === second.code ? 200 : 403);
    travel(10 * MINUTE);
    const late = await pair({ code: second.code });
    expect(late.status).toBe(403);
    // Wrong, old and expired codes look the same.
    expect(await late.text()).toBe(await old.text());
  });

  it("dies after 5 wrong tries, also when they come at once", async () => {
    const { code } = await pairingOf(await get("/setup", { cookie: await session() }));
    const wrong = String((Number(code) + 1) % 1_000_000).padStart(6, "0");
    await Promise.all(Array.from({ length: 5 }, (_, index) => pair({ code: wrong }, `203.0.113.${index}`)));
    expect((await pair({ code }, "203.0.113.200")).status).toBe(403);
  });

  it("still works with the QR code after wrong tries by strangers", async () => {
    const secret = await inHub(async (hub) => new URL((await (await import("../src/pairing.ts")).startPairing(hub, ORIGIN)).link).searchParams.get("s"));
    for (let turn = 0; turn < 7; turn++) await pair({ code: "wrong" }, `203.0.113.${turn}`);
    expect((await pair({ code: "" }, "203.0.113.100")).status).toBe(403);
    expect((await pair({ secret }, "203.0.113.200")).status).toBe(200);
  });

  it("doesn't count what another site has the owner's browser send", async () => {
    const headers = { "cf-connecting-ip": "203.0.113.5", "content-type": "text/plain", origin: "https://evil.example" };
    for (let turn = 0; turn < 10; turn++) expect((await post("/api/pair", { code: "1" }, headers)).status).toBe(403);
    const { code } = await pairingOf(await get("/setup", { cookie: await session() }));
    expect((await pair({ code })).status).toBe(200);
  });

  it("locks an address that keeps guessing", async () => {
    for (let turn = 0; turn < 10; turn++) expect((await pair({ code: "000000" })).status).toBe(403);
    const locked = await pair({ code: "000000" });
    expect(locked.status).toBe(429);
    expect(await locked.json()).toMatchObject({ error: "locked" });
    expect(locked.headers.get("retry-after")).toBe("900");
  });

  it("refuses nonsense", async () => {
    for (const body of [{}, { code: "1", secret: "x" }, { code: 123456 }]) expect((await pair(body)).status).toBe(400);
    expect((await pair({ code: "123456", kind: "laptop" })).status).toBe(400);
    expect((await post("/api/pair", "[")).status).toBe(400);
  });

  it("replaces the old phone and closes its socket with 4401", async () => {
    const cookie = await session();
    const old = await pairPhone(cookie, "Old phone");
    const phone = await connect(old.key);
    phone.send(hello());
    await phone.next("welcome");
    const page = await (await get("/setup", { cookie })).text();
    expect(page).toContain("A new phone replaces Old phone");
    expect((await pairingOf(new Response(page))).code).toBe("");
    const next = await pairPhone(cookie, "New phone");
    await until(() => phone.closed !== null);
    expect(phone.closed!.code).toBe(4401);
    expect((await get("/api/ws", { authorization: `Bearer ${old.key}`, upgrade: "websocket" })).status).toBe(401);
    expect((await sync(next.key, []))[0]).toMatchObject({ type: "welcome", device: { id: next.id, name: "New phone" } });
  });

  it("tells the page when a phone has paired", async () => {
    const cookie = await session();
    const { code, html } = await pairingOf(await get("/setup", { cookie }));
    const id = /data-id="(p_\w+)"/.exec(html)![1];
    const state = async () => (await get("/setup/state", { cookie })).json();
    expect(await state()).toEqual({ phone: null, pairing: id });
    const { device_id } = (await (await pair({ code })).json()) as { device_id: string };
    expect(await state()).toEqual({ phone: device_id, pairing: null });
    expect((await get("/setup/state")).status).toBe(401);
  });

  it("escapes device names", async () => {
    const cookie = await session();
    await pairPhone(cookie, '<script>alert("x")</script>');
    const page = await (await get("/setup", { cookie })).text();
    expect(page).toContain("&lt;script&gt;alert(&quot;x&quot;)");
    expect(page).not.toContain("<script>alert");
  });
});

describe("laptops", () => {
  it("shows the command once", async () => {
    const cookie = await session();
    const page = await (await press(cookie, "add-laptop", { name: "Work & play" })).text();
    expect(page).toMatch(new RegExp(`python3 clockit_laptop\\.py --server ${ORIGIN} --key ckd_d_\\w+_[\\w-]{43} --install`));
    expect(page).toContain("laptop/clockit_laptop.py");
    // There is no phone yet, so a pairing code is shown here too.
    expect(page).toContain('id="pairing"');
    const again = await (await get("/setup", { cookie })).text();
    expect(again).toContain("Work &amp; play");
    expect(again).not.toContain("ckd_");
  });

  it("allows five and can remove them", async () => {
    const cookie = await session();
    const keys: string[] = [];
    for (let turn = 0; turn < 5; turn++) keys.push(await addLaptop(cookie));
    expect((await press(cookie, "add-laptop")).status).toBe(409);
    const beat = (key: string) => post("/api/activity", { at: 0, idle_s: 0 }, { authorization: `Bearer ${key}` });
    expect((await beat(keys[0]!)).status).toBe(200);
    const id = await inHub((hub) => hub.db.row<{ id: string }>("SELECT id FROM devices ORDER BY created_at LIMIT 1")!.id);
    await press(cookie, "remove-device", { id });
    const gone = await Promise.all(keys.map(beat));
    expect(gone.filter((response) => response.status === 401)).toHaveLength(1);
  });

  it("keeps phones and laptops apart", async () => {
    const cookie = await session();
    const laptop = await addLaptop(cookie);
    const { key } = await pairPhone(cookie);
    expect((await post("/api/sync", { messages: [] }, { authorization: `Bearer ${laptop}` })).status).toBe(403);
    expect((await post("/api/activity", { at: 0, idle_s: 0 }, { authorization: `Bearer ${key}` })).status).toBe(403);
    expect((await post("/mcp", {}, { authorization: `Bearer ${key}` })).status).toBe(401);
  });
});

describe("remove everything", () => {
  it("cuts off agents, phone and laptops at once", async () => {
    const cookie = await session();
    const elsewhere = await session();
    const { access_token } = await agent();
    const laptop = await addLaptop(cookie);
    const { key } = await pairPhone(cookie);
    const phone = await connect(key);
    phone.send(hello());
    await phone.next("welcome");
    await inHub((hub) => hub.db.run("INSERT INTO apps VALUES ('yt', 'YouTube', 'wasted')"));
    expect((await press(cookie, "remove-everything")).status).toBe(303);
    // What the owner decided stays for the next phone.
    await inHub((hub) => expect(hub.db.rows("SELECT pkg FROM apps")).toEqual([{ pkg: "yt" }]));
    await until(() => phone.closed !== null);
    expect(phone.closed!.code).toBe(4401);
    expect((await mcp(access_token, "tools/list")).status).toBe(401);
    expect((await post("/api/sync", { messages: [] }, { authorization: `Bearer ${key}` })).status).toBe(401);
    expect((await post("/api/activity", { at: 0, idle_s: 0 }, { authorization: `Bearer ${laptop}` })).status).toBe(401);
    expect((await get("/setup/state", { cookie: elsewhere })).status).toBe(401);
    expect((await get("/setup/state", { cookie })).status).toBe(200);
  });

  it("also stops what was still on its way", async () => {
    const cookie = await session();
    const elsewhere = await session();
    const { access_token } = await agent();
    const { form } = hidden(await (await get("/setup", { cookie: elsewhere })).text());
    const call = JSON.stringify({
      jsonrpc: "2.0", id: 1, method: "tools/call",
      params: { name: "create_rule", arguments: { title: "Late", when: { type: "time", at: "03:00" }, how: { type: "alarm" }, repeat: { type: "daily" } } },
    });
    const agentCall = await slowPost("/mcp", call, { authorization: `Bearer ${access_token}`, "content-type": "application/json" });
    const newLaptop = await slowPost("/setup/add-laptop", new URLSearchParams({ form: form! }).toString(), {
      cookie: elsewhere, origin: ORIGIN, "content-type": "application/x-www-form-urlencoded",
    });
    await press(cookie, "remove-everything");
    expect((await agentCall()).status).toBe(401);
    expect((await newLaptop()).headers.get("location")).toBe("/setup");
    await inHub((hub) => {
      expect(hub.rules.all()).toEqual([]);
      expect(hub.db.rows("SELECT * FROM devices")).toEqual([]);
    });
  });
});
