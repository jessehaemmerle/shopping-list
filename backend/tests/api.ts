import { validateResponse } from "./openapi";

/**
 * Calls the Next.js route handlers directly (no HTTP server) and validates
 * every response against openapi.yaml.
 */
type Handler = (req: Request, ctx: { params: Promise<Record<string, string>> }) => Promise<Response>;
type RouteModule = Partial<Record<"GET" | "POST" | "PUT" | "PATCH" | "DELETE", Handler>>;

const ROUTES: [string, () => Promise<RouteModule>][] = [
  ["/v1/health", () => import("../app/v1/health/route")],
  ["/v1/auth/sign-up", () => import("../app/v1/auth/sign-up/route")],
  ["/v1/auth/sign-in", () => import("../app/v1/auth/sign-in/route")],
  ["/v1/auth/sign-out", () => import("../app/v1/auth/sign-out/route")],
  ["/v1/me", () => import("../app/v1/me/route")],
  ["/v1/me/sessions", () => import("../app/v1/me/sessions/route")],
  ["/v1/me/sessions/:id", () => import("../app/v1/me/sessions/[id]/route")],
  ["/v1/households", () => import("../app/v1/households/route")],
  ["/v1/households/current", () => import("../app/v1/households/current/route")],
  ["/v1/households/invites", () => import("../app/v1/households/invites/route")],
  ["/v1/households/join", () => import("../app/v1/households/join/route")],
  ["/v1/households/leave", () => import("../app/v1/households/leave/route")],
  ["/v1/lists", () => import("../app/v1/lists/route")],
  ["/v1/lists/:id", () => import("../app/v1/lists/[id]/route")],
  ["/v1/lists/:id/items", () => import("../app/v1/lists/[id]/items/route")],
  ["/v1/lists/:id/clear-checked", () => import("../app/v1/lists/[id]/clear-checked/route")],
  ["/v1/items/suggestions", () => import("../app/v1/items/suggestions/route")],
  ["/v1/items/:id", () => import("../app/v1/items/[id]/route")],
  ["/v1/scans", () => import("../app/v1/scans/route")],
  ["/v1/scans/:id/undo", () => import("../app/v1/scans/[id]/undo/route")],
  ["/v1/products/unknown", () => import("../app/v1/products/unknown/route")],
  ["/v1/products/:ean", () => import("../app/v1/products/[ean]/route")],
  ["/v1/products/:ean/override", () => import("../app/v1/products/[ean]/override/route")],
  ["/v1/events", () => import("../app/v1/events/route")],
  ["/v1/push-tokens", () => import("../app/v1/push-tokens/route")],
];

function match(path: string): { load: () => Promise<RouteModule>; params: Record<string, string> } {
  const clean = path.split("?")[0]!;
  for (const [pattern, load] of ROUTES) {
    const names: string[] = [];
    const re = new RegExp(`^${pattern.replace(/:([a-z]+)/g, (_m, n: string) => (names.push(n), "([^/]+)"))}$`);
    const m = re.exec(clean);
    if (m) return { load, params: Object.fromEntries(names.map((n, i) => [n, decodeURIComponent(m[i + 1]!)])) };
  }
  throw new Error(`No route for ${path}`);
}

export type ApiResponse<T = any> = { status: number; body: T; headers: Headers };

export async function call<T = any>(
  method: "GET" | "POST" | "PUT" | "PATCH" | "DELETE",
  path: string,
  opts: { token?: string; body?: unknown; rawBody?: string; headers?: Record<string, string>; validate?: boolean } = {},
): Promise<ApiResponse<T>> {
  const { load, params } = match(path);
  const mod = await load();
  const handler = mod[method];
  if (!handler) throw new Error(`${method} not exported for ${path}`);
  const headers: Record<string, string> = { ...opts.headers };
  if (opts.token) headers.authorization = `Bearer ${opts.token}`;
  let body: string | undefined;
  if (opts.rawBody !== undefined) body = opts.rawBody;
  else if (opts.body !== undefined) {
    body = JSON.stringify(opts.body);
    headers["content-type"] = "application/json";
  }
  const req = new Request(`http://localhost${path}`, { method, headers, body });
  const res = await handler(req, { params: Promise.resolve(params) });
  const text = await res.text();
  const parsed = text ? JSON.parse(text) : undefined;
  if (opts.validate !== false) validateResponse(method, path, res.status, parsed);
  return { status: res.status, body: parsed as T, headers: res.headers };
}

/** Opens the SSE stream; returns a reader of parsed events and a close function. */
export async function openEvents(token: string) {
  const { load } = match("/v1/events");
  const mod = await load();
  const controller = new AbortController();
  const res = await mod.GET!(new Request("http://localhost/v1/events", { headers: { authorization: `Bearer ${token}` }, signal: controller.signal }), {
    params: Promise.resolve({}),
  });
  if (res.status !== 200) throw new Error(`SSE status ${res.status}: ${await res.text()}`);
  const reader = res.body!.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  const events: { event: string; data: any }[] = [];

  async function next(timeoutMs = 3000): Promise<{ event: string; data: any }> {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const queued = events.shift();
      if (queued) return queued;
      const remaining = deadline - Date.now();
      if (remaining <= 0) throw new Error("Timed out waiting for SSE event");
      const chunk = await Promise.race([
        reader.read(),
        new Promise<never>((_, reject) => setTimeout(() => reject(new Error("Timed out waiting for SSE event")), remaining)),
      ]);
      if (chunk.done) throw new Error("SSE stream closed");
      buffer += decoder.decode(chunk.value, { stream: true });
      let idx: number;
      while ((idx = buffer.indexOf("\n\n")) >= 0) {
        const block = buffer.slice(0, idx);
        buffer = buffer.slice(idx + 2);
        const event = /^event: (.+)$/m.exec(block)?.[1];
        const data = /^data: (.+)$/m.exec(block)?.[1];
        if (event && data) events.push({ event, data: JSON.parse(data) });
      }
    }
  }
  return {
    next,
    close: async () => {
      controller.abort();
      await reader.cancel().catch(() => {});
    },
  };
}

let counter = 0;

/** Registers a user; optionally creates a household. */
export async function registerUser(opts: { name?: string; household?: string | false; platform?: "ios" | "android" | "web" } = {}) {
  counter++;
  const email = `user${counter}-${Date.now()}@example.at`;
  const res = await call("POST", "/v1/auth/sign-up", {
    body: { email, password: "correct horse battery", name: opts.name ?? `User ${counter}`, platform: opts.platform ?? "ios", device_name: "Test-iPhone" },
  });
  if (res.status !== 201) throw new Error(`sign-up failed: ${res.status} ${JSON.stringify(res.body)}`);
  const token: string = res.body.token;
  let householdId: string | null = null;
  let defaultListId: string | null = null;
  if (opts.household !== false) {
    const hh = await call("POST", "/v1/households", { token, body: { name: opts.household ?? "WG Testgasse" } });
    if (hh.status !== 201) throw new Error(`household failed: ${hh.status} ${JSON.stringify(hh.body)}`);
    householdId = hh.body.id;
    const lists = await call("GET", "/v1/lists", { token });
    defaultListId = lists.body.lists[0].id;
  }
  return { token, email, userId: res.body.user.id as string, householdId, defaultListId };
}

export function scanEvent(ean: string, overrides: Partial<{ mode: "add" | "remove"; quantity: number; list_id: string; client_event_id: string }> = {}) {
  return {
    client_event_id: overrides.client_event_id ?? crypto.randomUUID(),
    ean,
    mode: overrides.mode ?? "add",
    quantity: overrides.quantity ?? 1,
    scanned_at: new Date().toISOString(),
    ...(overrides.list_id ? { list_id: overrides.list_id } : {}),
  };
}
