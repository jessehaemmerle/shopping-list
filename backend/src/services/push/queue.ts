import { and, eq, ne } from "drizzle-orm";
import type { DbOrTx } from "../../db/client";
import { householdMembers, pendingPushItems } from "../../db/schema";

/**
 * Queues a "new item" notification for every other household member
 * (SPEC §5.5). The dispatcher bundles them per user (max one push per 5 min).
 */
export async function queueNewItemPush(db: DbOrTx, householdId: string, actorUserId: string, itemName: string): Promise<void> {
  const others = await db
    .select({ userId: householdMembers.userId })
    .from(householdMembers)
    .where(and(eq(householdMembers.householdId, householdId), ne(householdMembers.userId, actorUserId)));
  if (!others.length) return;
  await db.insert(pendingPushItems).values(others.map((o) => ({ userId: o.userId, itemName })));
}
