import { and, desc, eq, gt } from "drizzle-orm";
import { getAuth } from "../auth/auth";
import type { AuthContext } from "../auth/session";
import { getDb } from "../db/client";
import { households, pushTokens, sessions, users } from "../db/schema";
import { ApiError, notFound } from "../lib/errors";
import { hashToken } from "../lib/hash";
import { loginFailureLimiter } from "../lib/rate-limit";
import { iso } from "./dto";
import { loadHousehold, removeMembership, type HouseholdDto } from "./households";
import { sql } from "drizzle-orm";

type Platform = "ios" | "android" | "web";
type ClientInfo = { userAgent?: string | null | undefined; ip?: string | null | undefined };

export type AuthResult = {
  token: string;
  user: { id: string; email: string; name: string };
  household: HouseholdDto | null;
};

function authHeaders(client: ClientInfo): Headers {
  const headers = new Headers();
  if (client.userAgent) headers.set("user-agent", client.userAgent.slice(0, 300));
  return headers;
}

/** Maps Better Auth errors to our error format. */
function mapAuthError(err: unknown): never {
  const e = err as { statusCode?: number; status?: number | string; body?: { code?: string; message?: string } };
  const code = e?.body?.code ?? "";
  if (code.startsWith("USER_ALREADY_EXISTS")) throw new ApiError(409, "email_taken", "An account with this e-mail already exists");
  if (code === "INVALID_EMAIL_OR_PASSWORD" || code === "INVALID_PASSWORD" || code === "USER_NOT_FOUND") {
    throw new ApiError(401, "invalid_credentials", "E-mail or password is wrong");
  }
  if (code === "PASSWORD_TOO_SHORT" || code === "PASSWORD_TOO_LONG" || code === "INVALID_EMAIL") {
    throw new ApiError(400, "validation_failed", e.body?.message ?? code);
  }
  throw err;
}

async function finishSession(token: string, platform: Platform, deviceName: string | undefined, client: ClientInfo) {
  await getDb()
    .update(sessions)
    .set({ platform, deviceName: deviceName?.trim() || null, lastUsedAt: new Date(), ipAddress: null, userAgent: client.userAgent?.slice(0, 300) ?? null })
    .where(eq(sessions.token, hashToken(token)));
}

async function householdOf(userId: string): Promise<HouseholdDto | null> {
  const db = getDb();
  const [membership] = await db.execute<{ household_id: string }>(sql`select household_id from household_members where user_id = ${userId} limit 1`);
  return membership ? loadHousehold(db, membership.household_id, userId) : null;
}

export async function signUp(
  input: { email: string; password: string; name: string; platform: Platform; device_name?: string | undefined },
  client: ClientInfo,
): Promise<AuthResult> {
  const email = input.email.trim().toLowerCase();
  let result: { token: string | null; user: { id: string; email: string; name: string } };
  try {
    result = await getAuth().api.signUpEmail({
      body: { email, password: input.password, name: input.name.trim() },
      headers: authHeaders(client),
    });
  } catch (err) {
    mapAuthError(err);
  }
  if (!result.token) throw new Error("Sign-up did not create a session");
  await finishSession(result.token, input.platform, input.device_name, client);
  return { token: result.token, user: { id: result.user.id, email: result.user.email, name: result.user.name }, household: null };
}

export async function signIn(
  input: { email: string; password: string; platform: Platform; device_name?: string | undefined },
  client: ClientInfo,
): Promise<AuthResult> {
  const email = input.email.trim().toLowerCase();
  // Failed attempts per address, independent of the client IP (credential stuffing via many IPs).
  const failureKey = `email:${email}`;
  loginFailureLimiter.check(failureKey);
  let result: { token: string; user: { id: string; email: string; name: string } };
  try {
    result = await getAuth().api.signInEmail({ body: { email, password: input.password }, headers: authHeaders(client) });
  } catch (err) {
    try {
      mapAuthError(err);
    } catch (mapped) {
      if (mapped instanceof ApiError && mapped.status === 401) loginFailureLimiter.consume(failureKey);
      throw mapped;
    }
  }
  await finishSession(result.token, input.platform, input.device_name, client);
  return {
    token: result.token,
    user: { id: result.user.id, email: result.user.email, name: result.user.name },
    household: await householdOf(result.user.id),
  };
}

/** Revokes the current session; its push tokens go with it (FK cascade). */
export async function signOut(ctx: AuthContext): Promise<void> {
  await getDb().delete(sessions).where(eq(sessions.id, ctx.sessionId));
}

export async function getMe(ctx: AuthContext) {
  const [user] = await getDb().select({ id: users.id, email: users.email, name: users.name }).from(users).where(eq(users.id, ctx.userId));
  if (!user) throw notFound("User");
  return { user, household: ctx.householdId ? await loadHousehold(getDb(), ctx.householdId, ctx.userId) : null };
}

export async function listSessions(ctx: AuthContext) {
  const rows = await getDb()
    .select()
    .from(sessions)
    .where(and(eq(sessions.userId, ctx.userId), gt(sessions.expiresAt, new Date())))
    .orderBy(desc(sessions.lastUsedAt));
  return {
    sessions: rows.map((s) => ({
      id: s.id,
      platform: s.platform,
      device_name: s.deviceName,
      created_at: iso(s.createdAt)!,
      last_used_at: iso(s.lastUsedAt),
      expires_at: iso(s.expiresAt)!,
      current: s.id === ctx.sessionId,
    })),
  };
}

export async function deleteSession(ctx: AuthContext, sessionId: string): Promise<void> {
  const rows = await getDb()
    .delete(sessions)
    .where(and(eq(sessions.id, sessionId), eq(sessions.userId, ctx.userId)))
    .returning({ id: sessions.id });
  if (!rows.length) throw notFound("Session");
}

/**
 * DELETE /v1/me (SPEC §8): removes the user with sessions, accounts, push
 * tokens and scan events (FK cascades). Items stay on the shared list
 * without author. The household goes with its last member.
 */
export async function deleteAccount(ctx: AuthContext): Promise<void> {
  await getDb().transaction(async (tx) => {
    if (ctx.householdId) {
      await tx.execute(sql`select 1 from ${households} where ${households.id} = ${ctx.householdId} for update`);
      await removeMembership(tx, ctx.householdId, ctx.userId);
    }
    await tx.delete(users).where(eq(users.id, ctx.userId));
  });
}

export async function registerPushToken(ctx: AuthContext, input: { platform: "apns" | "fcm"; token: string }): Promise<void> {
  await getDb()
    .insert(pushTokens)
    .values({ userId: ctx.userId, sessionId: ctx.sessionId, platform: input.platform, token: input.token })
    .onConflictDoUpdate({
      target: pushTokens.token,
      set: { userId: ctx.userId, sessionId: ctx.sessionId, platform: input.platform, updatedAt: new Date() },
    });
}

export async function deletePushToken(ctx: AuthContext, token: string): Promise<void> {
  await getDb().delete(pushTokens).where(and(eq(pushTokens.token, token), eq(pushTokens.userId, ctx.userId)));
}
