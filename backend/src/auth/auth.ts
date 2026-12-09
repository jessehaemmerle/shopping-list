import { betterAuth, type BetterAuthOptions } from "better-auth";
import { drizzleAdapter } from "better-auth/adapters/drizzle";
import { bearer } from "better-auth/plugins";
import { getDb } from "../db/client";
import * as schema from "../db/schema";
import { env } from "../lib/env";
import { hashToken } from "../lib/hash";
import { uuidv7 } from "../lib/uuid";

const SESSION_MODELS = new Set(["session", "sessions"]);
export const SESSION_TTL_SECONDS = 60 * 60 * 24 * 90; // 90 days, sliding (see session.ts)

type AnyAdapter = Record<string, unknown> & { transaction?: unknown };
type Where = { field: string; value: unknown; operator?: string; connector?: string; mode?: string };

/**
 * Wraps the Better Auth database adapter so that session tokens are only
 * stored as SHA-256 hashes (SPEC §4 "Token nur als Hash"). Better Auth keeps
 * working with plain tokens; the hash is applied on every write and lookup.
 */
function hashSessionTokens<T extends AnyAdapter>(adapter: T): T {
  const isSession = (model: unknown) => typeof model === "string" && SESSION_MODELS.has(model);

  const hashWhere = (where: Where[] | undefined) => {
    let plain: string | undefined;
    const mapped = where?.map((w) => {
      if (w.field === "token" && typeof w.value === "string") {
        plain = w.value;
        return { ...w, value: hashToken(w.value) };
      }
      return w;
    });
    return { mapped, plain };
  };
  const restore = <R>(row: R, plain: string | undefined): R => {
    if (plain && row && typeof row === "object" && "token" in row) {
      return { ...row, token: plain } as R;
    }
    return row;
  };

  const wrapped: AnyAdapter = { ...adapter };
  const call = (name: string, args: Record<string, unknown>) =>
    (adapter[name] as (a: Record<string, unknown>) => Promise<unknown>)(args);

  wrapped.create = async (args: { model: string; data: Record<string, unknown> }) => {
    if (!isSession(args.model) || typeof args.data.token !== "string") return call("create", args);
    const plain = args.data.token;
    const row = await call("create", { ...args, data: { ...args.data, token: hashToken(plain) } });
    return restore(row, plain);
  };

  for (const name of ["findOne", "findMany", "count", "delete", "deleteMany", "consumeOne"]) {
    if (typeof adapter[name] !== "function") continue;
    wrapped[name] = async (args: { model: string; where?: Where[] }) => {
      if (!isSession(args.model)) return call(name, args);
      const { mapped, plain } = hashWhere(args.where);
      const result = await call(name, { ...args, where: mapped });
      if (Array.isArray(result)) return result.map((r) => restore(r, plain));
      return restore(result, plain);
    };
  }

  for (const name of ["update", "updateMany", "incrementOne"]) {
    if (typeof adapter[name] !== "function") continue;
    wrapped[name] = async (args: { model: string; where?: Where[]; update?: Record<string, unknown>; set?: Record<string, unknown> }) => {
      if (!isSession(args.model)) return call(name, args);
      const { mapped, plain } = hashWhere(args.where);
      const hashField = (obj?: Record<string, unknown>) =>
        obj && typeof obj.token === "string" ? { ...obj, token: hashToken(obj.token) } : obj;
      const result = await call(name, { ...args, where: mapped, update: hashField(args.update), set: hashField(args.set) });
      return restore(result, plain);
    };
  }

  if (typeof adapter.transaction === "function") {
    const original = adapter.transaction as (cb: (tx: AnyAdapter) => Promise<unknown>) => Promise<unknown>;
    wrapped.transaction = (cb: (tx: AnyAdapter) => Promise<unknown>) => original((tx) => cb(hashSessionTokens(tx)));
  }
  return wrapped as T;
}

function createAuth() {
  const base = drizzleAdapter(getDb(), {
    provider: "pg",
    schema: {
      users: schema.users,
      sessions: schema.sessions,
      accounts: schema.accounts,
      verifications: schema.verifications,
    },
  });
  const database = ((options: BetterAuthOptions) => hashSessionTokens(base(options) as unknown as AnyAdapter)) as unknown as typeof base;

  return betterAuth({
    appName: "Piepliste",
    baseURL: env().APP_BASE_URL,
    basePath: "/v1/auth",
    secret: env().BETTER_AUTH_SECRET,
    database,
    user: { modelName: "users" },
    account: { modelName: "accounts" },
    verification: { modelName: "verifications" },
    session: {
      modelName: "sessions",
      expiresIn: SESSION_TTL_SECONDS,
      updateAge: 60 * 60 * 24,
      additionalFields: {
        deviceName: { type: "string", required: false, input: false },
        platform: { type: "string", required: false, input: false, defaultValue: "web" },
      },
    },
    emailAndPassword: {
      enabled: true,
      minPasswordLength: 8,
      maxPasswordLength: 128,
      autoSignIn: true,
    },
    // Our routes apply the limits from SPEC §6 themselves.
    rateLimit: { enabled: false },
    telemetry: { enabled: false },
    advanced: {
      database: { generateId: () => uuidv7() },
    },
    plugins: [bearer()],
  });
}

export type Auth = ReturnType<typeof createAuth>;
const globalForAuth = globalThis as unknown as { __einkaufAuth?: Auth };

export function getAuth(): Auth {
  globalForAuth.__einkaufAuth ??= createAuth();
  return globalForAuth.__einkaufAuth;
}
