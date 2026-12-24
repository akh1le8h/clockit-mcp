import { ASSETS } from "./pages/assets.ts";
import { homePage, messagePage } from "./pages/authorize.ts";
import { isLocalHost, json, MAX_BODY, Problem, problemJson } from "./util.ts";

export { Hub } from "./hub.ts";

/** Sends each request to the one Hub. What needs no state is answered here, so that strangers' traffic doesn't wake it. */

const GET = ["GET"];
const POST = ["POST"];

const HUB_ROUTES: Record<string, string[]> = {
  "/setup": GET,
  "/setup/state": GET,
  "/.well-known/oauth-protected-resource": GET,
  "/.well-known/oauth-protected-resource/mcp": GET,
  "/.well-known/oauth-authorization-server": GET,
  "/oauth/register": POST,
  "/oauth/authorize": ["GET", "POST"],
  "/oauth/token": POST,
  "/oauth/revoke": POST,
  "/mcp": POST,
  "/api/pair": POST,
  "/api/ws": GET,
  "/api/sync": POST,
  "/api/activity": POST,
};
for (const action of ["sign-in", "sign-out", "pair", "add-laptop", "remove-device", "sign-out-agent", "sign-out-agents", "remove-everything"]) {
  // A GET is someone going back or reloading. They are sent to /setup.
  HUB_ROUTES[`/setup/${action}`] = ["GET", "POST"];
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const { pathname: path } = url;
    const { method } = request;
    const reading = method === "GET" || method === "HEAD";

    if (url.protocol === "http:" && !isLocalHost(url.hostname)) {
      if (reading && !request.headers.has("authorization")) return Response.redirect(`https://${url.host}${path}${url.search}`, 301);
      return problemJson(new Problem("https_only", "Use https://.", 403));
    }

    if (reading) {
      if (path === "/health") return json({ ok: true, name: "clockit", proto: 1 });
      if (path === "/") return homePage();
      if (Object.hasOwn(ASSETS, path)) return ASSETS[path]!();
    }

    const methods = Object.hasOwn(HUB_ROUTES, path) ? HUB_ROUTES[path]! : null;
    if (!methods) {
      return path.startsWith("/api/") || path.startsWith("/.well-known/") || !reading
        ? problemJson(new Problem("not_found", "There is nothing here.", 404))
        : messagePage("Nothing here", "This address doesn't exist on this server.", 404, { href: "/", text: "Go to the start" });
    }
    if (!methods.includes(method)) {
      const answer = problemJson(new Problem("method_not_allowed", `Use ${methods.join(" or ")}.`, 405));
      answer.headers.set("allow", methods.join(", "));
      return answer;
    }
    if (Number(request.headers.get("content-length") ?? 0) > MAX_BODY) return problemJson(new Problem("too_large", "That is more than 1 MB.", 413));
    return env.HUB.getByName("owner").fetch(request);
  },
} satisfies ExportedHandler<Env>;
