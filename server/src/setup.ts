import { checkForm, checkOrigin, checkPassword, cookie, endSession, FORM_COOKIE, formToken, session, setCookie, signInIsOn, startSession } from "./auth/owner.ts";
import { signOutAgents, signOutClient } from "./auth/tokens.ts";
import { addDevice, deviceById, drawKey, laptopsOf, MAX_LAPTOPS, phoneOf, removeDevice } from "./devices.ts";
import type { Hub } from "./hub.ts";
import { redirect } from "./pages/layout.ts";
import { setupPage, type SetupView, signInOffPage, signInPage } from "./pages/setup.ts";
import { pairingState, startPairing } from "./pairing.ts";
import { clock, json, newSecret, oneLine, Problem, readForm, sha256 } from "./util.ts";

/** /setup and the forms on it. */

const FORM_COOKIE_SECONDS = 1800;

export async function setup(hub: Hub, request: Request, path: string, origin: string): Promise<Response> {
  const action = path.slice("/setup/".length);
  if (request.method === "GET") {
    if (action === "state") return (await session(hub, request)) ? json(pairingState(hub)) : json({ error: "unauthorized", message: "Sign in first." }, 401);
    if (action) return redirect("/setup");
    if (!signInIsOn(hub)) return signInOffPage();
    const owner = await session(hub, request);
    if (!owner) return showSignIn(hub, request);
    return show(hub, owner, origin, {});
  }

  if (!signInIsOn(hub)) return signInOffPage();
  if (action === "sign-in") return signIn(hub, request, origin);
  const owner = await session(hub, request);
  if (!owner) return redirect("/setup");
  try {
    checkOrigin(request, origin);
    const form = await readForm(request);
    // The session may have been ended while the form came in.
    if (!(await session(hub, request))) return redirect("/setup");
    await checkForm(hub, owner, "setup", form.get("form"));
    return await act(hub, action, form, owner, origin);
  } catch (error) {
    if (error instanceof Problem) return show(hub, owner, origin, { error });
    throw error;
  }
}

async function showSignIn(hub: Hub, request: Request, error?: Problem): Promise<Response> {
  const bound = cookie(request, FORM_COOKIE) || newSecret();
  return signInPage(await formToken(hub, bound, "sign-in"), [setCookie(FORM_COOKIE, bound, FORM_COOKIE_SECONDS, "Lax")], error);
}

async function signIn(hub: Hub, request: Request, origin: string): Promise<Response> {
  let browser: string;
  try {
    checkOrigin(request, origin);
    const form = await readForm(request);
    await checkForm(hub, cookie(request, FORM_COOKIE), "sign-in", form.get("form"));
    browser = await checkPassword(hub, request, form.get("password") ?? "");
  } catch (error) {
    if (error instanceof Problem) return showSignIn(hub, request, error);
    throw error;
  }
  return redirect("/setup", [await startSession(hub), browser]);
}

async function show(hub: Hub, owner: string, origin: string, extra: Partial<SetupView>): Promise<Response> {
  const phone = phoneOf(hub);
  return setupPage({
    origin,
    now: clock.now(),
    form: await formToken(hub, owner, "setup"),
    phone,
    phoneConnected: hub.phoneOnline,
    // Without a phone, pairing one is what the owner came for.
    pairing: phone || extra.pairing ? null : await startPairing(hub, origin),
    laptops: laptopsOf(hub),
    laptopKey: null,
    agents: hub.agents(),
    ...extra,
  });
}

async function act(hub: Hub, action: string, form: URLSearchParams, owner: string, origin: string): Promise<Response> {
  switch (action) {
    case "pair":
      return show(hub, owner, origin, { pairing: await startPairing(hub, origin) });
    case "add-laptop": {
      const drawn = await drawKey();
      if (laptopsOf(hub).length >= MAX_LAPTOPS) throw new Problem("too_many", "Five laptops are the most. Remove one first.", 409);
      const name = oneLine(form.get("name") ?? "", 40) || "My laptop";
      addDevice(hub, "laptop", drawn, name, null);
      hub.push(hub.status());
      return show(hub, owner, origin, { laptopKey: { name, key: drawn.key } });
    }
    case "remove-device": {
      const device = deviceById(hub, form.get("id") ?? "");
      if (device) removeDevice(hub, device);
      hub.push(hub.status());
      return redirect("/setup");
    }
    case "sign-out-agent":
      signOutClient(hub, form.get("id") ?? "");
      return redirect("/setup");
    case "sign-out-agents":
      signOutAgents(hub);
      return redirect("/setup");
    case "remove-everything": {
      const mine = await sha256(owner);
      hub.removeAll();
      hub.db.run("DELETE FROM sessions WHERE hash <> ?", mine);
      return redirect("/setup");
    }
    case "sign-out":
      return redirect("/setup", [await endSession(hub, owner)]);
    default:
      throw new Problem("not_found", "There is no such action.", 404);
  }
}
