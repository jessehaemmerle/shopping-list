import { and, asc, eq, ne, sql } from "drizzle-orm";
import type { DbOrTx } from "../db/client";
import { getDb } from "../db/client";
import { listItems, shoppingLists, type ShoppingListRow } from "../db/schema";
import { conflict, notFound } from "../lib/errors";
import type { HouseholdContext } from "../auth/session";
import { toListDto, type ListDto } from "./dto";
import { listChanged, publish } from "./events";

export const DEFAULT_LIST_NAME = "Einkaufsliste";

/** Loads a list only if it belongs to the household; otherwise 404 (SPEC §8). */
export async function getOwnedList(db: DbOrTx, householdId: string, listId: string): Promise<ShoppingListRow> {
  const [row] = await db
    .select()
    .from(shoppingLists)
    .where(and(eq(shoppingLists.id, listId), eq(shoppingLists.householdId, householdId)))
    .limit(1);
  if (!row) throw notFound("List");
  return row;
}

export async function getDefaultList(db: DbOrTx, householdId: string): Promise<ShoppingListRow> {
  const [row] = await db
    .select()
    .from(shoppingLists)
    .where(eq(shoppingLists.householdId, householdId))
    .orderBy(sql`${shoppingLists.isDefault} desc`, asc(shoppingLists.position), asc(shoppingLists.createdAt))
    .limit(1);
  if (!row) throw notFound("List");
  return row;
}

async function openCount(db: DbOrTx, listId: string): Promise<number> {
  const [row] = await db
    .select({ n: sql<number>`count(*)::int` })
    .from(listItems)
    .where(and(eq(listItems.listId, listId), eq(listItems.status, "open")));
  return row?.n ?? 0;
}

export async function getLists(ctx: HouseholdContext): Promise<{ lists: ListDto[] }> {
  const rows = await getDb()
    .select({
      list: shoppingLists,
      // Explicitly qualified: drizzle renders bare column names inside select().
      open: sql<number>`(select count(*)::int from list_items li where li.list_id = "shopping_lists"."id" and li.status = 'open')`,
    })
    .from(shoppingLists)
    .where(eq(shoppingLists.householdId, ctx.householdId))
    .orderBy(asc(shoppingLists.position), asc(shoppingLists.createdAt));
  return { lists: rows.map((r) => toListDto(r.list, r.open)) };
}

export async function createList(ctx: HouseholdContext, input: { name: string }): Promise<ListDto> {
  return getDb().transaction(async (tx) => {
    const [max] = await tx
      .select({ p: sql<number>`coalesce(max(${shoppingLists.position}), -1)::int` })
      .from(shoppingLists)
      .where(eq(shoppingLists.householdId, ctx.householdId));
    const [row] = await tx
      .insert(shoppingLists)
      .values({ householdId: ctx.householdId, name: input.name.trim(), position: (max?.p ?? -1) + 1 })
      .returning();
    await publish(tx, ctx.householdId, listChanged(row!.id));
    return toListDto(row!, 0);
  });
}

export async function updateList(
  ctx: HouseholdContext,
  listId: string,
  input: { name?: string | undefined; position?: number | undefined; is_default?: true | undefined },
): Promise<ListDto> {
  return getDb().transaction(async (tx) => {
    const list = await getOwnedList(tx, ctx.householdId, listId);
    if (input.is_default && !list.isDefault) {
      await tx
        .update(shoppingLists)
        .set({ isDefault: false })
        .where(and(eq(shoppingLists.householdId, ctx.householdId), ne(shoppingLists.id, listId), eq(shoppingLists.isDefault, true)));
    }
    const [row] = await tx
      .update(shoppingLists)
      .set({
        ...(input.name !== undefined ? { name: input.name.trim() } : {}),
        ...(input.position !== undefined ? { position: input.position } : {}),
        ...(input.is_default ? { isDefault: true } : {}),
        updatedAt: new Date(),
      })
      .where(eq(shoppingLists.id, listId))
      .returning();
    await publish(tx, ctx.householdId, listChanged(listId));
    return toListDto(row!, await openCount(tx, listId));
  });
}

export async function deleteList(ctx: HouseholdContext, listId: string): Promise<void> {
  await getDb().transaction(async (tx) => {
    const list = await getOwnedList(tx, ctx.householdId, listId);
    if (list.isDefault) throw conflict("default_list", "The default list cannot be deleted");
    await tx.delete(shoppingLists).where(eq(shoppingLists.id, listId));
    await publish(tx, ctx.householdId, listChanged(listId, true));
  });
}
