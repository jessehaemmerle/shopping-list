import { ZodError, type ZodType } from "zod";
import { bearerToken, resolveToken, type AuthContext } from "../auth/session";
import { ApiError } from "./errors";
import { env } from "./env";

type RouteParams = { params: Promise<Record<string, string>> };
type Handler = (req: Request, route: RouteParams) => Promise<Response>;
type AuthedHandler = (req: Request, ctx: AuthContext, params: Record<string, string>) => Promise<Response>;

export function json(body: unknown, status = 200, headers?: Record<string, string>): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", ...headers },
  });
}

/**
 * Optional object references are omitted instead of sent as `null`
 * (openapi.yaml): code generators handle optional references much better
 * than `oneOf: [$ref, null]`.
 */
export function omitNull<T extends object, K extends keyof T>(value: T, ...keys: K[]): T {
  const copy = { ...value };
  for (const key of keys) if (copy[key] === null) delete copy[key];
  return copy;
}

export function noContent(): Response {
  return new Response(null, { status: 204, headers: { "cache-control": "no-store" } });
}

export function errorResponse(err: unknown): Response {
  if (err instanceof ApiError) {
    return json({ error: { code: err.code, message: err.message }, ...err.extra }, err.status, err.headers);
  }
  if (err instanceof ZodError) {
    const message = err.issues
      .slice(0, 5)
      .map((i) => `${i.path.join(".") || "body"}: ${i.message}`)
      .join("; ");
    return json({ error: { code: "validation_failed", message } }, 400);
  }
  console.error("[api] unhandled error", err);
  return json({ error: { code: "internal_error", message: "Internal server error" } }, 500);
}

/** Wraps a route handler with uniform error handling. */
export function route(handler: Handler): Handler {
  return async (req, routeParams) => {
    try {
      return await handler(req, routeParams);
    } catch (err) {
      return errorResponse(err);
    }
  };
}

/** Route that requires a valid bearer token. */
export function authed(handler: AuthedHandler): Handler {
  return route(async (req, routeParams) => {
    const ctx = await resolveToken(bearerToken(req.headers.get("authorization")));
    const params = routeParams?.params ? await routeParams.params : {};
    return handler(req, ctx, params);
  });
}

const MAX_BODY_BYTES = 256 * 1024;

/** Reads and validates a JSON body with zod. */
export async function parseBody<T>(req: Request, schema: ZodType<T>): Promise<T> {
  const length = Number(req.headers.get("content-length") ?? "0");
  if (length > MAX_BODY_BYTES) throw new ApiError(413, "payload_too_large", "Request body too large");
  const text = await req.text();
  if (text.length > MAX_BODY_BYTES) throw new ApiError(413, "payload_too_large", "Request body too large");
  let data: unknown;
  try {
    data = text.length ? JSON.parse(text) : undefined;
  } catch {
    throw new ApiError(400, "invalid_json", "Body is not valid JSON");
  }
  return schema.parse(data);
}

export function parseQuery<T>(req: Request, schema: ZodType<T>): T {
  const url = new URL(req.url);
  return schema.parse(Object.fromEntries(url.searchParams.entries()));
}

export function parseParams<T>(params: Record<string, string>, schema: ZodType<T>): T {
  const result = schema.safeParse(params);
  // Malformed IDs cannot exist: answer like an unknown ID.
  if (!result.success) throw new ApiError(404, "not_found", "Resource not found");
  return result.data;
}

/** Client IP for rate limiting. Proxy headers are only trusted with TRUST_PROXY=true. */
export function clientIp(req: Request): string {
  if (env().TRUST_PROXY) {
    const forwarded = req.headers.get("x-forwarded-for")?.split(",")[0]?.trim();
    if (forwarded) return forwarded;
    const real = req.headers.get("x-real-ip");
    if (real) return real;
  }
  return "direct";
}
