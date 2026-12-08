import { and, asc, eq, gt, inArray, isNull, lte, or, sql } from "drizzle-orm";
import { getDb } from "../../db/client";
import { pendingPushItems, pushDispatchState, pushTokens, sessions } from "../../db/schema";
import { buildPushMessage } from "./message";
import type { PushSender } from "./sender";

export const BUNDLE_WINDOW_MS = 5 * 60_000;

/**
 * Sends at most one bundled push per user and 5 minutes (SPEC §5.5).
 * Devices with an open SSE stream are skipped; invalid tokens are deleted.
 */
export async function dispatchPushes(sender: PushSender, now = new Date()): Promise<{ users: number; sent: number; removedTokens: number }> {
  const db = getDb();
  const windowStart = new Date(now.getTime() - BUNDLE_WINDOW_MS);
  const due = await db
    .selectDistinct({ userId: pendingPushItems.userId })
    .from(pendingPushItems)
    .leftJoin(pushDispatchState, eq(pushDispatchState.userId, pendingPushItems.userId))
    .where(or(isNull(pushDispatchState.lastSentAt), lte(pushDispatchState.lastSentAt, windowStart)))
    .limit(500);

  let sent = 0;
  let removedTokens = 0;
  for (const { userId } of due) {
    // Claim the pending items by deleting them (safe with several instances).
    const items = await db.delete(pendingPushItems).where(eq(pendingPushItems.userId, userId)).returning();
    if (!items.length) continue;
    items.sort((a, b) => a.createdAt.getTime() - b.createdAt.getTime());
    const message = buildPushMessage(items.map((i) => i.itemName));

    const tokens = await db
      .select({ id: pushTokens.id, platform: pushTokens.platform, token: pushTokens.token })
      .from(pushTokens)
      .innerJoin(sessions, eq(sessions.id, pushTokens.sessionId))
      .where(
        and(
          eq(pushTokens.userId, userId),
          gt(sessions.expiresAt, now),
          or(isNull(sessions.sseActiveUntil), lte(sessions.sseActiveUntil, now)),
        ),
      )
      .orderBy(asc(pushTokens.createdAt));
    if (!tokens.length) continue;

    const invalid: string[] = [];
    for (const t of tokens) {
      const result = await sender.send(t.platform, t.token, message);
      if (result === "ok") sent++;
      if (result === "invalid_token") invalid.push(t.id);
    }
    if (invalid.length) {
      await db.delete(pushTokens).where(inArray(pushTokens.id, invalid));
      removedTokens += invalid.length;
    }
    await db
      .insert(pushDispatchState)
      .values({ userId, lastSentAt: now })
      .onConflictDoUpdate({ target: pushDispatchState.userId, set: { lastSentAt: now, updatedAt: sql`now()` } });
  }
  return { users: due.length, sent, removedTokens };
}
