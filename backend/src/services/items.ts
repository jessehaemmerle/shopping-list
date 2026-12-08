import { and, asc, desc, eq, ilike, isNull, sql } from "drizzle-orm";
import type { Tx } from "../db/client";
import { getDb } from "../db/client";
import { deletedListItems, listItems, productOverrides, shoppingLists, type Category, type ListItemRow } from "../db/schema";
import { ApiError, badRequest, notFound } from "../lib/errors";
import type { HouseholdContext } from "../auth/session";
import { toItemDto, type ItemDto } from "./dto";
import { itemDeleted, itemUpserted, publish } from "./events";
import { getOwnedList } from "./lists";
import { queueNewItemPush } from "./push/queue";

/** Tombstones are kept this long; older cursors get a full reset. */
export const TOMBSTONE_RETENTION_DAYS = 30;
const CURSOR_MAX_AGE_MS = (TOMBSTONE_RETENTION_DAYS - 1) * 86_400_000;

type Cursor = { xmin: string; at: number };

export function encodeCursor(c: Cursor): string {
  return `v1.${c.xmin}.${c.at}`;
}

export function decodeCursor(value: string): Cursor | null {
  const m = /^v1\.(\d{1,20})\.(\d{1,15})$/.exec(value);
  if (!m) return null;
  return { xmin: m[1]!, at: Number(m[2]) };
}

/**
 * GET /v1/lists/{id}/items (SPEC §5.4). The cursor is the xmin of the read
 * snapshot: every transaction that was not visible to this read has an xid
 * >= xmin, so `change_xid >= cursor` never misses a late commit. Items may
 * be delivered twice; clients upsert by id.
 */
export async function getItems(ctx: HouseholdContext, listId: string, since: string | undefined, now = new Date()) {
  let cursor: Cursor | null = null;
  if (since !== undefined) {
    cursor = decodeCursor(since);
    if (!cursor) throw badRequest("Invalid cursor", "invalid_cursor");
  }
  const reset = !cursor || now.getTime() - cursor.at > CURSOR_MAX_AGE_MS;

  return getDb().transaction(
    async (tx) => {
      await getOwnedList(tx, ctx.householdId, listId);
      const [snap] = await tx.execute<{ xmin: string }>(sql`select pg_snapshot_xmin(pg_current_snapshot())::text as xmin`);
      const next = encodeCursor({ xmin: snap!.xmin, at: now.getTime() });

      if (reset) {
        const rows = await tx.select().from(listItems).where(eq(listItems.listId, listId)).orderBy(asc(listItems.createdAt));
        return { items: rows.map(toItemDto), deleted: [] as string[], cursor: next, reset: since !== undefined };
      }
      const rows = await tx
        .select()
        .from(listItems)
        .where(and(eq(listItems.listId, listId), sql`${listItems.changeXid} >= ${cursor!.xmin}::xid8`))
        .orderBy(asc(listItems.createdAt));
      const deleted = await tx
        .select({ id: deletedListItems.id })
        .from(deletedListItems)
        .where(and(eq(deletedListItems.listId, listId), sql`${deletedListItems.changeXid} >= ${cursor!.xmin}::xid8`));
      return { items: rows.map(toItemDto), deleted: deleted.map((d) => d.id), cursor: next, reset: false };
    },
    { isolationLevel: "repeatable read", accessMode: "read only" },
  );
}

async function loadOwnedItem(tx: Tx, householdId: string, itemId: string): Promise<ListItemRow> {
  const [row] = await tx
    .select({ item: listItems })
    .from(listItems)
    .innerJoin(shoppingLists, eq(shoppingLists.id, listItems.listId))
    .where(and(eq(listItems.id, itemId), eq(shoppingLists.householdId, householdId)))
    .for("update", { of: listItems })
    .limit(1);
  if (!row) throw notFound("Item");
  return row.item;
}

/** Category for a hand-written name: last used category in the household, else sonstiges. */
async function guessCategory(tx: Tx, householdId: string, name: string): Promise<Category> {
  const [row] = await tx
    .select({ category: listItems.category })
    .from(listItems)
    .innerJoin(shoppingLists, eq(shoppingLists.id, listItems.listId))
    .where(and(eq(shoppingLists.householdId, householdId), sql`lower(${listItems.name}) = lower(${name})`))
    .orderBy(desc(listItems.updatedAt))
    .limit(1);
  return row?.category ?? "sonstiges";
}

/** POST /v1/lists/{id}/items: add by hand; an open item with the same name (no EAN) is incremented. */
export async function createItem(
  ctx: HouseholdContext,
  listId: string,
  input: { name: string; quantity?: number | undefined; category?: Category | undefined },
): Promise<ItemDto> {
  const name = input.name.replace(/\s+/g, " ").trim();
  if (!name) throw badRequest("Name must not be empty", "validation_failed");
  const quantity = input.quantity ?? 1;
  return getDb().transaction(async (tx) => {
    await getOwnedList(tx, ctx.householdId, listId);
    const [existing] = await tx
      .select()
      .from(listItems)
      .where(and(eq(listItems.listId, listId), isNull(listItems.ean), eq(listItems.status, "open"), sql`lower(${listItems.name}) = lower(${name})`))
      .for("update")
      .limit(1);
    let row: ListItemRow;
    if (existing) {
      [row] = (await tx
        .update(listItems)
        .set({ quantity: existing.quantity + quantity, ...(input.category ? { category: input.category } : {}) })
        .where(eq(listItems.id, existing.id))
        .returning()) as [ListItemRow];
    } else {
      const category = input.category ?? (await guessCategory(tx, ctx.householdId, name));
      [row] = (await tx.insert(listItems).values({ listId, name, quantity, category, addedByUserId: ctx.userId }).returning()) as [ListItemRow];
      await queueNewItemPush(tx, ctx.householdId, ctx.userId, name);
    }
    const item = toItemDto(row);
    await publish(tx, ctx.householdId, itemUpserted(item));
    return item;
  });
}

/** PATCH /v1/items/{id} with optimistic locking (SPEC §5.4). */
export async function updateItem(
  ctx: HouseholdContext,
  itemId: string,
  input: { version: number; status?: "open" | "checked" | undefined; quantity?: number | undefined; name?: string | undefined; category?: Category | undefined },
): Promise<ItemDto> {
  return getDb().transaction(async (tx) => {
    const current = await loadOwnedItem(tx, ctx.householdId, itemId);
    if (current.version !== input.version) {
      throw new ApiError(409, "version_conflict", "The item was changed in the meantime", { item: toItemDto(current) });
    }
    const name = input.name?.replace(/\s+/g, " ").trim();
    if (input.name !== undefined && !name) throw badRequest("Name must not be empty", "validation_failed");

    // Re-opening a checked item while another open item with the same EAN exists: merge.
    if (input.status === "open" && current.status === "checked" && current.ean) {
      const [open] = await tx
        .select()
        .from(listItems)
        .where(and(eq(listItems.listId, current.listId), eq(listItems.ean, current.ean), eq(listItems.status, "open")))
        .for("update")
        .limit(1);
      if (open) {
        const [merged] = await tx
          .update(listItems)
          .set({ quantity: open.quantity + (input.quantity ?? current.quantity) })
          .where(eq(listItems.id, open.id))
          .returning();
        await tx.delete(listItems).where(eq(listItems.id, current.id));
        await publish(tx, ctx.householdId, itemDeleted(current.id, current.listId));
        const item = toItemDto(merged!);
        await publish(tx, ctx.householdId, itemUpserted(item));
        return item;
      }
    }

    const statusChange =
      input.status === undefined || input.status === current.status
        ? {}
        : input.status === "checked"
          ? { status: "checked" as const, checkedAt: new Date() }
          : { status: "open" as const, checkedAt: null };
    const [row] = await tx
      .update(listItems)
      .set({
        ...statusChange,
        ...(input.quantity !== undefined ? { quantity: input.quantity } : {}),
        ...(name !== undefined ? { name, needsName: false } : {}),
        ...(input.category !== undefined ? { category: input.category } : {}),
      })
      .where(eq(listItems.id, itemId))
      .returning();
    const item = toItemDto(row!);
    await publish(tx, ctx.householdId, itemUpserted(item));
    return item;
  });
}

export async function deleteItem(ctx: HouseholdContext, itemId: string): Promise<void> {
  await getDb().transaction(async (tx) => {
    const current = await loadOwnedItem(tx, ctx.householdId, itemId);
    await tx.delete(listItems).where(eq(listItems.id, itemId));
    await publish(tx, ctx.householdId, itemDeleted(current.id, current.listId));
  });
}

export async function clearChecked(ctx: HouseholdContext, listId: string): Promise<{ deleted: string[] }> {
  return getDb().transaction(async (tx) => {
    await getOwnedList(tx, ctx.householdId, listId);
    const rows = await tx
      .delete(listItems)
      .where(and(eq(listItems.listId, listId), eq(listItems.status, "checked")))
      .returning({ id: listItems.id });
    for (const r of rows) await publish(tx, ctx.householdId, itemDeleted(r.id, listId));
    return { deleted: rows.map((r) => r.id) };
  });
}

function escapeLike(value: string): string {
  return value.replace(/[\\%_]/g, (c) => `\\${c}`);
}

/** GET /v1/items/suggestions: names used in the household plus own product names. */
export async function suggestions(ctx: HouseholdContext, q: string) {
  const prefix = `${escapeLike(q.trim())}%`;
  const db = getDb();
  const fromItems = await db
    .selectDistinctOn([sql`lower(${listItems.name})`], { name: listItems.name, category: listItems.category, ean: listItems.ean })
    .from(listItems)
    .innerJoin(shoppingLists, eq(shoppingLists.id, listItems.listId))
    .where(and(eq(shoppingLists.householdId, ctx.householdId), ilike(listItems.name, prefix), eq(listItems.needsName, false)))
    .orderBy(sql`lower(${listItems.name})`, desc(listItems.updatedAt))
    .limit(10);
  const fromOverrides = await db
    .select({ name: productOverrides.name, category: productOverrides.category, ean: productOverrides.ean })
    .from(productOverrides)
    .where(and(eq(productOverrides.householdId, ctx.householdId), ilike(productOverrides.name, prefix)))
    .limit(10);
  const seen = new Set<string>();
  const out: { name: string; category: Category; ean: string | null }[] = [];
  for (const s of [...fromOverrides.map((o) => ({ ...o, category: o.category ?? ("sonstiges" as Category) })), ...fromItems]) {
    const key = s.name.toLowerCase();
    if (seen.has(key)) continue;
    seen.add(key);
    out.push(s);
    if (out.length === 10) break;
  }
  return { suggestions: out };
}
