import { describe, expect, it } from "vitest";
import { exports } from "cloudflare:workers";
import { freshServer, get, ORIGIN, post } from "./helpers.ts";

freshServer();

describe("routing", () => {
  it("answers health", async () => {
    const response = await get("/health");
    expect(await response.json()).toEqual({ ok: true, name: "clockit", proto: 1 });
  });

  it("has a front page without data", async () => {
    const page = await (await get("/")).text();
    expect(page).toContain('href="/setup"');
    expect(page).toContain("This is a ClockIt server");
  });

  it.each(["/", "/setup", "/nowhere", "/oauth/authorize"])("sends strict headers with %s", async (path) => {
    const { headers } = await get(path);
    const policy = headers.get("content-security-policy")!;
    expect(policy).toContain("default-src 'none'");
    expect(policy).toContain("frame-ancestors 'none'");
    expect(policy).toContain("base-uri 'none'");
    expect(policy).not.toContain("unsafe");
    expect(headers.get("cache-control")).toBe("no-store");
    expect(headers.get("x-frame-options")).toBe("DENY");
    expect(headers.get("referrer-policy")).toBe("same-origin");
    expect(headers.get("x-content-type-options")).toBe("nosniff");
  });

  it("has no inline scripts or styles on its pages", async () => {
    for (const path of ["/", "/setup"]) {
      const page = await (await get(path)).text();
      expect(page).not.toMatch(/<script(?![^>]*src=)|<style|\sstyle=|\son[a-z]+=/i);
    }
  });

  it("answers unknown paths and methods in the right shape", async () => {
    expect((await get("/api/nope")).status).toBe(404);
    expect(await (await get("/api/nope")).json()).toMatchObject({ error: "not_found" });
    expect((await get("/constructor")).status).toBe(404);
    const wrong = await get("/mcp");
    expect(wrong.status).toBe(405);
    expect(wrong.headers.get("allow")).toBe("POST");
  });

  it("only speaks https outside of development", async () => {
    const plain = (init: RequestInit) => exports.default.fetch(new Request("http://clockit.example/setup", { redirect: "manual", ...init }));
    const moved = await plain({});
    expect(moved.status).toBe(301);
    expect(moved.headers.get("location")).toBe("https://clockit.example/setup");
    expect((await plain({ method: "POST" })).status).toBe(403);
    expect((await plain({ headers: { authorization: "Bearer x" } })).status).toBe(403);
  });

  it("refuses bodies over 1 MB, also without a length", async () => {
    expect((await post("/api/pair", "x".repeat(1_000_001))).status).toBe(413);
    const chunk = new Uint8Array(400_000).fill(120);
    const body = new ReadableStream({
      start(controller) {
        for (let turn = 0; turn < 4; turn++) controller.enqueue(chunk);
        controller.close();
      },
    });
    const response = await exports.default.fetch(new Request(`${ORIGIN}/oauth/register`, { method: "POST", body }));
    expect(response.status).toBe(413);
  });
});
