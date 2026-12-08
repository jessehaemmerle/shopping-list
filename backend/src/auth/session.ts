import { and, eq, gt } from "drizzle-orm";
import { getDb } from "../db/client";
import { householdMembers, sessions } from "../db/schema";
import { unauthorized, noHousehold } from "../lib/errors";
import { hashToken } from "../lib/hash";
import { SESSION_TTL_SECONDS } from "./auth";

export type AuthContext = {
  userId: string;
  sessionId: string;
  householdId: string | null;
  role: "owner" | "member" | null;
};

export type HouseholdContext = AuthContext & { householdId: string; role: "owner" | "member" };

const TOUCH_INTERVAL_MS = 5 * 60_000;
const EXTEND_WHEN_LEFT_MS = (SESSION_TTL_SECONDS * 1000 * 2) / 3;

export function bearerToken(header: string | null): string | null {
  if (!header) return null;
  const match = /^Bearer\s+(\S+)\s*$/i.exec(header);
  return match?.[1] ?? null;
}

/**
 * Resolves `Authorization: Bearer <token>` to the user and household.
 * Sessions slide: they are extended to 90 days when less than 60 remain.
 */
export async function resolveToken(token: string | null): Promise<AuthContext> {
  if (!token || token.length > 512) throw unauthorized();
  const db = getDb();
  const now = new Date();
  const rows = await db
    .select({
      sessionId: sessions.id,
      userId: sessions.userId,
      expiresAt: sessions.expiresAt,
      lastUsedAt: sessions.lastUsedAt,
      householdId: householdMembers.householdId,
      role: householdMembers.role,
    })
    .from(sessions)
    .leftJoin(householdMembers, eq(householdMembers.userId, sessions.userId))
    .where(and(eq(sessions.token, hashToken(token)), gt(sessions.expiresAt, now)))
    .limit(1);
  const row = rows[0];
  if (!row) throw unauthorized();

  const touch = !row.lastUsedAt || now.getTime() - row.lastUsedAt.getTime() > TOUCH_INTERVAL_MS;
  const extend = row.expiresAt.getTime() - now.getTime() < EXTEND_WHEN_LEFT_MS;
  if (touch || extend) {
    await db
      .update(sessions)
      .set({
        lastUsedAt: now,
        ...(extend ? { expiresAt: new Date(now.getTime() + SESSION_TTL_SECONDS * 1000) } : {}),
      })
      .where(eq(sessions.id, row.sessionId));
  }
  return { userId: row.userId, sessionId: row.sessionId, householdId: row.householdId, role: row.role };
}

export function requireHousehold(ctx: AuthContext): HouseholdContext {
  if (!ctx.householdId || !ctx.role) throw noHousehold();
  return ctx as HouseholdContext;
}
