import { describe, expect, it } from "vitest";
import { isRedirect } from "../src/auth/oauth.ts";
import {
  agent, approve, ask, codeFor, cookieOf, DAY, exchange, freshServer, get, hidden, HOUR, inHub, mcp, MINUTE, newClient, ORIGIN, PASSWORD, post, postForm, press, REDIRECT, refresh, register, session, travel, type Tokens, VERIFIER,
} from "./helpers.ts";

freshServer();

const works = async (token: string) => (await mcp(token, "tools/list")).status === 200;
const errorOf = async (response: Response) => ((await response.json()) as { error: string }).error;

describe("discovery", () => {
  it("points from /mcp to the sign-in", async () => {
    const response = await post("/mcp", {});
    expect(response.status).toBe(401);
    expect(response.headers.get("www-authenticate")).toBe(`Bearer resource_metadata="${ORIGIN}/.well-known/oauth-protected-resource/mcp"`);
    for (const path of ["/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp"]) {
      expect(await (await get(path)).json()).toMatchObject({ resource: `${ORIGIN}/mcp`, authorization_servers: [ORIGIN] });
    }
    expect(await (await get("/.well-known/oauth-authorization-server")).json()).toMatchObject({
      issuer: ORIGIN,
      code_challenge_methods_supported: ["S256"],
      token_endpoint_auth_methods_supported: ["none"],
      authorization_response_iss_parameter_supported: true,
    });
  });
});

describe("registration", () => {
  it.each([
    "https://agent.example/callback",
    "https://agent.example:8443/cb?x=1",
    "http://localhost:33418/cb",
    "http://127.0.0.1/cb",
    "http://[::1]:9000/cb",
  ])("takes %s", (address) => expect(isRedirect(address)).toBe(true));

  it.each([
    "http://agent.example/callback",
    "http://localhost.evil.example/cb",
    "javascript:alert(1)",
    "data:text/html,hi",
    "myapp://callback",
    "https://agent.example/cb#x",
    "https://agent.example@evil.example/cb",
    "https://user:pw@agent.example/cb",
    "https://@evil.example/cb",
    "https:evil.example/cb",
    "https:/evil.example/cb",
    "https://evil.example;script-src/cb",
    "https://evil.example\\@agent.example/cb",
    "https://agent.example/cb\r\nset-cookie: a=b",
    "https://agent.example/ cb",
    "//agent.example/cb",
    "https://",
    "",
    7,
  ])("refuses %s", (address) => expect(isRedirect(address)).toBe(false));

  it("gives out a public client", async () => {
    const response = await register({ token_endpoint_auth_method: "client_secret_post" });
    expect(response.status).toBe(201);
    const client = (await response.json()) as Record<string, unknown>;
    expect(client).toMatchObject({ token_endpoint_auth_method: "none", redirect_uris: [REDIRECT], client_name: "Test agent" });
    expect(client).not.toHaveProperty("client_secret");
  });

  it("refuses bad ones in the OAuth shape", async () => {
    for (const redirect_uris of [undefined, [], ["http://evil.example/"], [REDIRECT, "javascript:1"], Array(11).fill(REDIRECT)]) {
      const response = await register({ redirect_uris });
      expect(response.status).toBe(400);
      expect(await errorOf(response)).toBe("invalid_redirect_uri");
    }
  });

  it("allows 10 an hour from one address, and spoofed headers don't help", async () => {
    for (let turn = 0; turn < 10; turn++) expect((await register()).status).toBe(201);
    const refused = await register();
    expect(refused.status).toBe(429);
    expect(Number(refused.headers.get("retry-after"))).toBeGreaterThan(3000);
    const spoofed = await post("/oauth/register", { redirect_uris: [REDIRECT] }, { "cf-connecting-ip": "192.0.2.9", "x-forwarded-for": "8.8.8.8", "x-real-ip": "8.8.8.8" });
    expect(spoofed.status).toBe(429);
    expect((await register({}, "192.0.2.10")).status).toBe(201);
    travel(HOUR);
    expect((await register()).status).toBe(201);
  });

  it("keeps at most 50 clients and gives up unfinished ones first", async () => {
    const { client } = await agent();
    for (let turn = 0; turn < 60; turn++) expect((await register({}, `198.51.100.${turn}`)).status).toBe(201);
    await inHub((hub) => expect(hub.db.count("clients")).toBe(50));
    expect((await get(`/oauth/authorize?${new URLSearchParams(await ask(client))}`)).status).toBe(200);
  });

  it("forgets a client that never signed in after a day", async () => {
    const client = await newClient();
    travel(DAY);
    expect((await get(`/oauth/authorize?${new URLSearchParams(await ask(client))}`)).status).toBe(400);
  });
});

describe("approval", () => {
  it("names the app and where it returns to", async () => {
    const client = await newClient({ client_name: 'Agent <img src=x onerror="alert(1)">\u202e' });
    const page = await get(`/oauth/authorize?${new URLSearchParams(await ask(client))}`);
    const html = await page.text();
    expect(html).toContain("Agent &lt;img src=x onerror=&quot;alert(1)&quot;&gt;</strong>");
    expect(html).toContain("<strong>agent.example</strong>");
    expect(html).not.toContain("<img src=x");
    expect(page.headers.getSetCookie()[0]).toMatch(/^__Host-clockit-form=[\w-]{43}; Path=\/; Max-Age=1800; Secure; HttpOnly; SameSite=Lax$/);
  });

  it("doesn't show names that can't be seen, nor hidden characters in them", async () => {
    const nameOf = async (client_name: string) => ((await (await register({ client_name })).json()) as { client_name: string }).client_name;
    for (const name of ["\u200d", "\u3164", "\u00ad\ufe0f", "\u2800"]) expect(await nameOf(name)).toBe("An app without a name");
    expect(await nameOf("Cla\u00adude\u061c\u{e0041}\u{e0100}")).toBe("Claude");
    expect(await nameOf("Family 👨‍👩‍👧 ❤️")).toBe("Family 👨‍👩‍👧 ❤️");
  });

  it.each([["https://10.0.2.2/cb", false], ["http://127.0.0.1:9000/cb", true]])("says of %s that it is on this device: %s", async (redirect_uri, local) => {
    const client = await newClient({ redirect_uris: [redirect_uri] });
    const html = await (await get(`/oauth/authorize?${new URLSearchParams(await ask(client, { redirect_uri }))}`)).text();
    expect(html.includes("(an app on this device)")).toBe(local);
  });

  it("wraps a long address, so that its end can't hide beside the screen", async () => {
    expect(await (await get("/style.css")).text()).toMatch(/^p \{[^}]*overflow-wrap: anywhere/m);
  });

  it("sends the code, the state and the issuer back", async () => {
    const client = await newClient();
    const response = await approve(await ask(client, { state: "a&b=c d" }));
    expect(response.status).toBe(303);
    const back = new URL(response.headers.get("location")!);
    expect(back.origin + back.pathname).toBe(REDIRECT);
    expect(back.searchParams.get("code")).toMatch(/^ckc_[\w-]{43}$/);
    expect(back.searchParams.get("state")).toBe("a&b=c d");
    expect(back.searchParams.get("iss")).toBe(ORIGIN);
  });

  it("keeps a query the redirect address already has", async () => {
    const redirect_uri = "https://agent.example/cb?tenant=7";
    const client = await newClient({ redirect_uris: [redirect_uri] });
    const response = await approve(await ask(client, { redirect_uri }));
    expect(response.headers.get("location")).toMatch(/^https:\/\/agent\.example\/cb\?tenant=7&code=ckc_/);
  });

  it("asks for the password even when the owner is signed in at /setup", async () => {
    const cookie = await session();
    const client = await newClient();
    const page = await get(`/oauth/authorize?${new URLSearchParams(await ask(client))}`, { cookie });
    expect(await page.text()).toContain('type="password"');
    const response = await postForm("/oauth/authorize", { ...(await ask(client)) }, { cookie, origin: ORIGIN });
    expect(response.status).toBe(403);
  });

  it("can be cancelled without a password", async () => {
    const client = await newClient();
    const response = await approve(await ask(client), { answer: "cancel" });
    const back = new URL(response.headers.get("location")!);
    expect(back.searchParams.get("error")).toBe("access_denied");
    expect(back.searchParams.has("code")).toBe(false);
  });

  it.each([
    ["an unknown client", { client_id: "c_unknown" }],
    ["another redirect address", { redirect_uri: "https://evil.example/callback" }],
    ["a redirect address with something added", { redirect_uri: `${REDIRECT}/` }],
    ["no PKCE", { code_challenge: "" }],
    ["plain PKCE", { code_challenge_method: "plain" }],
    ["a response type other than code", { response_type: "token" }],
    ["another resource", { resource: "https://other.example/mcp" }],
    ["a huge state", { state: "x".repeat(4001) }],
  ])("shows a page for %s and never redirects", async (_, more) => {
    const client = await newClient();
    const response = await get(`/oauth/authorize?${new URLSearchParams(await ask(client, more as unknown as Record<string, string>))}`);
    expect(response.status).toBe(400);
    expect(response.headers.has("location")).toBe(false);
  });

  it("refuses a parameter sent twice", async () => {
    const params = new URLSearchParams(await ask(await newClient()));
    params.append("redirect_uri", "https://evil.example/");
    expect((await get(`/oauth/authorize?${params}`)).status).toBe(400);
  });

  it("refuses forms from other sites, without a token, with a token of another form, and old ones", async () => {
    const params = await ask(await newClient());
    const open = async () => {
      const page = await get(`/oauth/authorize?${new URLSearchParams(params)}`);
      return { fields: { ...hidden(await page.text()), password: PASSWORD }, cookie: cookieOf(page) };
    };
    const send = async (fields: Record<string, string>, headers: Record<string, string>) => (await postForm("/oauth/authorize", fields, headers)).status;

    const { fields, cookie } = await open();
    expect(await send(fields, { cookie, origin: "https://evil.example" })).toBe(403);
    expect(await send(fields, { cookie, origin: "null" })).toBe(403);
    expect(await send(fields, { cookie })).toBe(403);
    expect(await send(fields, { origin: ORIGIN })).toBe(403);
    expect(await send({ ...fields, form: "" }, { cookie, origin: ORIGIN })).toBe(403);
    // The page showed one state, the form sends another.
    expect(await send({ ...fields, state: "other" }, { cookie, origin: ORIGIN })).toBe(403);
    const other = await open();
    expect(await send(fields, { cookie: other.cookie, origin: ORIGIN })).toBe(403);
    travel(31 * MINUTE);
    expect(await send(fields, { cookie, origin: ORIGIN })).toBe(403);
    const again = await open();
    expect(await send(again.fields, { cookie: again.cookie, origin: ORIGIN })).toBe(303);
  });
});

describe("tokens", () => {
  it("lets an agent in", async () => {
    const tokens = await agent();
    expect(tokens.access_token).toMatch(/^cka_[\w-]{43}$/);
    expect(tokens.refresh_token).toMatch(/^ckr_[\w-]{43}$/);
    expect(await works(tokens.access_token)).toBe(true);
  });

  it("stores only hashes", async () => {
    const tokens = await agent();
    const dump = await inHub((hub) => JSON.stringify([hub.db.rows("SELECT * FROM tokens"), hub.db.rows("SELECT * FROM kv"), hub.db.rows("SELECT * FROM sessions")]));
    for (const secret of [tokens.access_token, tokens.refresh_token, PASSWORD]) {
      expect(dump).not.toContain(secret);
      expect(dump).not.toContain(secret.slice(4));
    }
  });

  it.each([
    ["a wrong verifier", { code_verifier: `${VERIFIER}x` }],
    ["no verifier", { code_verifier: "" }],
    ["another redirect address", { redirect_uri: "https://evil.example/" }],
  ])("refuses a code with %s, and the code is spent", async (_, more) => {
    const client = await newClient();
    const code = await codeFor(client);
    const response = await exchange(client, code, more);
    expect(response.status).toBe(400);
    expect(await errorOf(response)).toBe("invalid_grant");
    expect((await exchange(client, code)).status).toBe(400);
  });

  it("refuses a code from another client", async () => {
    const code = await codeFor(await newClient());
    expect(await errorOf(await exchange(await newClient(), code))).toBe("invalid_grant");
  });

  it("refuses another resource and unknown grants and clients", async () => {
    const client = await newClient();
    expect(await errorOf(await exchange(client, await codeFor(client), { resource: "https://other.example/mcp" }))).toBe("invalid_target");
    expect(await errorOf(await exchange(client, "x", { grant_type: "password" }))).toBe("unsupported_grant_type");
    const unknown = await exchange("c_nobody", "x");
    expect(unknown.status).toBe(401);
    expect(await errorOf(unknown)).toBe("invalid_client");
    expect((await post("/oauth/token", { grant_type: "authorization_code" })).status).toBe(415);
  });

  it("works for clients that don't know about resource", async () => {
    const client = await newClient();
    const { resource: _, ...params } = await ask(client);
    const response = await approve(params);
    const code = new URL(response.headers.get("location")!).searchParams.get("code")!;
    const answer = await postForm("/oauth/token", { grant_type: "authorization_code", client_id: client, code, code_verifier: VERIFIER, redirect_uri: REDIRECT });
    expect(answer.status).toBe(200);
  });

  it("lets a code live for two minutes", async () => {
    const client = await newClient();
    const code = await codeFor(client);
    travel(2 * MINUTE);
    expect(await errorOf(await exchange(client, code))).toBe("invalid_grant");
  });

  it("revokes everything when a code comes back, also much later", async () => {
    const client = await newClient();
    const code = await codeFor(client);
    const tokens = (await (await exchange(client, code)).json()) as Tokens;
    expect(await works(tokens.access_token)).toBe(true);
    travel(30 * MINUTE);
    expect((await exchange(client, code)).status).toBe(400);
    expect(await works(tokens.access_token)).toBe(false);
    expect((await refresh(client, tokens.refresh_token)).status).toBe(400);
  });

  it("lets only one of many simultaneous exchanges through", async () => {
    const client = await newClient();
    const code = await codeFor(client);
    const answers = await Promise.all(Array.from({ length: 6 }, () => exchange(client, code)));
    expect(answers.filter((answer) => answer.status === 200).length).toBeLessThanOrEqual(1);
  });

  it("lets an access token live for an hour and a refresh token for 60 days", async () => {
    const { client, access_token, refresh_token } = await agent();
    travel(HOUR);
    const late = await mcp(access_token, "tools/list");
    expect(late.status).toBe(401);
    expect(late.headers.get("www-authenticate")).toContain('error="invalid_token"');
    travel(59 * DAY);
    const next = (await (await refresh(client, refresh_token)).json()) as Tokens;
    expect(await works(next.access_token)).toBe(true);
    travel(60 * DAY);
    expect((await refresh(client, next.refresh_token)).status).toBe(400);
  });

  it("replaces the refresh token on each use and honours the last one for 30 seconds", async () => {
    const { client, refresh_token } = await agent();
    const lost = (await (await refresh(client, refresh_token)).json()) as Tokens;
    expect(lost.refresh_token).not.toBe(refresh_token);
    travel(29_000);
    const again = (await (await refresh(client, refresh_token)).json()) as Tokens;
    expect(await works(again.access_token)).toBe(true);
    // The answer that got lost doesn't matter, the new one goes on.
    const third = await refresh(client, again.refresh_token);
    expect(third.status).toBe(200);
  });

  it("revokes everything when an old refresh token comes back", async () => {
    const { client, refresh_token } = await agent();
    const next = (await (await refresh(client, refresh_token)).json()) as Tokens;
    travel(31_000);
    expect((await refresh(client, refresh_token)).status).toBe(400);
    expect(await works(next.access_token)).toBe(false);
    expect((await refresh(client, next.refresh_token)).status).toBe(400);
  });

  it("doesn't honour the last one once its replacement was used", async () => {
    const { client, refresh_token } = await agent();
    const next = (await (await refresh(client, refresh_token)).json()) as Tokens;
    expect((await refresh(client, next.refresh_token)).status).toBe(200);
    expect((await refresh(client, refresh_token)).status).toBe(400);
    expect(await works(next.access_token)).toBe(false);
  });

  it("notices when two copies go on from the same token", async () => {
    const { client, refresh_token } = await agent();
    const mine = (await (await refresh(client, refresh_token)).json()) as Tokens;
    const theirs = (await (await refresh(client, refresh_token)).json()) as Tokens;
    expect((await refresh(client, theirs.refresh_token)).status).toBe(200);
    expect((await refresh(client, mine.refresh_token)).status).toBe(400);
    expect(await works(theirs.access_token)).toBe(false);
  });

  it("doesn't let another client use a refresh token", async () => {
    const { refresh_token } = await agent();
    expect((await refresh(await newClient(), refresh_token)).status).toBe(400);
  });

  it("revokes on request", async () => {
    const { client, access_token, refresh_token } = await agent();
    expect((await postForm("/oauth/revoke", { token: "ckr_unknown", client_id: client })).status).toBe(200);
    expect((await postForm("/oauth/revoke", { token: refresh_token, client_id: "c_other" })).status).toBe(200);
    expect(await works(access_token)).toBe(true);
    expect((await postForm("/oauth/revoke", { token: refresh_token, client_id: client })).status).toBe(200);
    expect(await works(access_token)).toBe(false);
  });

  it("only takes access tokens at /mcp", async () => {
    const { refresh_token, access_token } = await agent();
    expect(await works(refresh_token)).toBe(false);
    expect((await post("/mcp", {}, { authorization: `Basic ${access_token}` })).status).toBe(401);
    expect((await post(`/mcp?access_token=${access_token}`, {})).status).toBe(401);
  });

  it("signs out one agent or all of them at /setup", async () => {
    const cookie = await session();
    const one = await agent("One");
    const two = await agent("Two");
    expect((await press(cookie, "sign-out-agent", { id: one.client })).status).toBe(303);
    expect(await works(one.access_token)).toBe(false);
    expect(await works(two.access_token)).toBe(true);
    await press(cookie, "sign-out-agents");
    expect(await works(two.access_token)).toBe(false);
    expect((await refresh(two.client, two.refresh_token)).status).toBe(400);
    // The app is still known, so it can sign in again.
    expect((await approve(await ask(two.client))).status).toBe(303);
  });
});
