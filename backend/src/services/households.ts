import { randomInt } from "node:crypto";
import { and, asc, eq, gt, sql } from "drizzle-orm";
import type { DbOrTx, Tx } from "../db/client";
import { getDb } from "../db/client";
import { householdInvites, householdMembers, households, shoppingLists, users } from "../db/schema";
import { badRequest, conflict, notFound } from "../lib/errors";
import { env } from "../lib/env";
import type { AuthContext, HouseholdContext } from "../auth/session";
import { iso } from "./dto";
import { DEFAULT_LIST_NAME } from "./lists";

/** A–Z and 2–9 without the confusable I, O, 0, 1 (SPEC §4). */
export const INVITE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
export const INVITE_LENGTH = 8;
export const INVITE_DAYS = 7;

export function generateInviteCode(): string {
  let code = "";
  for (let i = 0; i < INVITE_LENGTH; i++) code += INVITE_ALPHABET[randomInt(INVITE_ALPHABET.length)];
  return code;
}

/** Accepts lower case, spaces and dashes ("abcd-efgh"). */
export function normalizeInviteCode(input: string): string | null {
  const code = input.toUpperCase().replace(/[\s-]/g, "");
  return new RegExp(`^[${INVITE_ALPHABET}]{${INVITE_LENGTH}}$`).test(code) ? code : null;
}

export type HouseholdDto = {
  id: string;
  name: string;
  role: "owner" | "member";
  members: { user_id: string; name: string; role: "owner" | "member"; joined_at: string }[];
};

export async function loadHousehold(db: DbOrTx, householdId: string, userId: string): Promise<HouseholdDto> {
  const [household] = await db.select().from(households).where(eq(households.id, householdId)).limit(1);
  if (!household) throw notFound("Household");
  const members = await db
    .select({ userId: householdMembers.userId, name: users.name, role: householdMembers.role, joinedAt: householdMembers.createdAt })
    .from(householdMembers)
    .innerJoin(users, eq(users.id, householdMembers.userId))
    .where(eq(householdMembers.householdId, householdId))
    .orderBy(asc(householdMembers.createdAt));
  const me = members.find((m) => m.userId === userId);
  if (!me) throw notFound("Household");
  return {
    id: household.id,
    name: household.name,
    role: me.role,
    members: members.map((m) => ({ user_id: m.userId, name: m.name, role: m.role, joined_at: iso(m.joinedAt)! })),
  };
}

export async function getHousehold(ctx: HouseholdContext): Promise<HouseholdDto> {
  return loadHousehold(getDb(), ctx.householdId, ctx.userId);
}

/** POST /v1/households: new household with the user as owner and a default list. */
export async function createHousehold(ctx: AuthContext, input: { name: string }): Promise<HouseholdDto> {
  if (ctx.householdId) throw conflict("already_in_household", "Leave your current household first");
  const name = input.name.trim();
  if (!name) throw badRequest("Name must not be empty", "validation_failed");
  return getDb().transaction(async (tx) => {
    const [household] = await tx.insert(households).values({ name }).returning();
    try {
      await tx.insert(householdMembers).values({ householdId: household!.id, userId: ctx.userId, role: "owner" });
    } catch (err) {
      if (isUniqueViolation(err)) throw conflict("already_in_household", "Leave your current household first");
      throw err;
    }
    await tx.insert(shoppingLists).values({ householdId: household!.id, name: DEFAULT_LIST_NAME, isDefault: true, position: 0 });
    return loadHousehold(tx, household!.id, ctx.userId);
  });
}

export async function createInvite(ctx: HouseholdContext, now = new Date()) {
  const expiresAt = new Date(now.getTime() + INVITE_DAYS * 86_400_000);
  for (let attempt = 0; attempt < 5; attempt++) {
    const code = generateInviteCode();
    const rows = await getDb()
      .insert(householdInvites)
      .values({ householdId: ctx.householdId, code, expiresAt, createdBy: ctx.userId })
      .onConflictDoNothing({ target: householdInvites.code })
      .returning();
    if (rows.length) {
      return { code, url: `${env().APP_BASE_URL.replace(/\/$/, "")}/join/${code}`, expires_at: expiresAt.toISOString() };
    }
  }
  throw new Error("Could not generate a unique invite code");
}

/** POST /v1/households/join: reusable until the invite expires. */
export async function joinHousehold(ctx: AuthContext, rawCode: string, now = new Date()): Promise<HouseholdDto> {
  const code = normalizeInviteCode(rawCode);
  if (!code) throw badRequest("Invite code has the wrong format", "invalid_invite_code");
  const [invite] = await getDb()
    .select()
    .from(householdInvites)
    .where(and(eq(householdInvites.code, code), gt(householdInvites.expiresAt, now)))
    .limit(1);
  if (!invite) throw notFound("Invite");
  if (ctx.householdId === invite.householdId) return loadHousehold(getDb(), invite.householdId, ctx.userId);
  if (ctx.householdId) throw conflict("already_in_household", "Leave your current household first");
  return getDb().transaction(async (tx) => {
    try {
      await tx.insert(householdMembers).values({ householdId: invite.householdId, userId: ctx.userId, role: "member" });
    } catch (err) {
      if (isUniqueViolation(err)) throw conflict("already_in_household", "Leave your current household first");
      throw err;
    }
    return loadHousehold(tx, invite.householdId, ctx.userId);
  });
}

/**
 * Removes the membership. The household is deleted with the last member;
 * if the owner leaves, the longest-standing member becomes owner.
 */
export async function removeMembership(tx: Tx, householdId: string, userId: string): Promise<void> {
  await tx.delete(householdMembers).where(and(eq(householdMembers.householdId, householdId), eq(householdMembers.userId, userId)));
  const remaining = await tx
    .select({ userId: householdMembers.userId, role: householdMembers.role })
    .from(householdMembers)
    .where(eq(householdMembers.householdId, householdId))
    .orderBy(asc(householdMembers.createdAt))
    .for("update");
  if (!remaining.length) {
    await tx.delete(households).where(eq(households.id, householdId));
    return;
  }
  if (!remaining.some((m) => m.role === "owner")) {
    await tx
      .update(householdMembers)
      .set({ role: "owner" })
      .where(and(eq(householdMembers.householdId, householdId), eq(householdMembers.userId, remaining[0]!.userId)));
  }
}

export async function leaveHousehold(ctx: HouseholdContext): Promise<void> {
  await getDb().transaction(async (tx) => {
    // Serialize concurrent leaves of the same household.
    await tx.execute(sql`select 1 from ${households} where ${households.id} = ${ctx.householdId} for update`);
    await removeMembership(tx, ctx.householdId, ctx.userId);
  });
}

export function isUniqueViolation(err: unknown): boolean {
  let e: unknown = err;
  for (let i = 0; i < 3 && e; i++) {
    if (typeof e === "object" && e !== null && (e as { code?: string }).code === "23505") return true;
    e = (e as { cause?: unknown }).cause;
  }
  return false;
}
