import { and, desc, eq, inArray, sql } from "drizzle-orm";
import type { Tx } from "../db/client";
import { getDb } from "../db/client";
import { listItems, scanEvents, shoppingLists, users, type ListItemRow } from "../db/schema";
import { conflict, notFound } from "../lib/errors";
import type { HouseholdContext } from "../auth/session";
import { normalizeBarcode, type NormalizedBarcode } from "./barcode";
import { iso, toItemDto, type ItemDto, type ProductDto } from "./dto";
import { itemDeleted, itemUpserted, publish } from "./events";
import { getDefaultList } from "./lists";
import { resolveProduct } from "./products";
import { queueNewItemPush } from "./push/queue";

export const UNDO_WINDOW_MS = 10 * 60_000;
const RESOLVE_CONCURRENCY = 8;

export type ScanStatus = "added" | "incremented" | "removed" | "decremented" | "not_on_list" | "invalid" | "duplicate";

export type ScanEventInput = {
  client_event_id: string;
  ean: string;
  mode: "add" | "remove";
  quantity: number;
  scanned_at: string;
  list_id?: string | undefined;
};

export type ScanResult = {
  client_event_id: string;
  status: ScanStatus;
  item: ItemDto | null;
  product: ProductDto | null;
};

async function mapLimit<T, R>(items: T[], limit: number, fn: (item: T) => Promise<R>): Promise<R[]> {
  const out: R[] = new Array(items.length);
  let next = 0;
  const workers = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (next < items.length) {
      const index = next++;
      out[index] = await fn(items[index]!);
    }
  });
  await Promise.all(workers);
  return out;
}

/**
 * POST /v1/scans (SPEC §5.2). Events are processed in order, each in its own
 * transaction. Product lookups (possibly Open Food Facts, 3 s timeout) run
 * up front and in parallel, outside of any transaction.
 */
export async function processScans(ctx: HouseholdContext, events: ScanEventInput[]): Promise<{ results: ScanResult[] }> {
  const db = getDb();

  // 1. Known client_event_ids are answered from the stored result.
  const ids = [...new Set(events.map((e) => e.client_event_id))];
  const known = new Map(
    (
      await db
        .select({ clientEventId: scanEvents.clientEventId, userId: scanEvents.userId, result: scanEvents.result })
        .from(scanEvents)
        .where(inArray(scanEvents.clientEventId, ids))
    ).map((r) => [r.clientEventId, r]),
  );

  // 2. Normalize and resolve products for the new events.
  const normalized = new Map<string, NormalizedBarcode | null>();
  for (const e of events) if (!known.has(e.client_event_id)) normalized.set(e.client_event_id, normalizeBarcode(e.ean));
  const eans = new Map<string, NormalizedBarcode>();
  for (const n of normalized.values()) if (n) eans.set(n.ean, n);
  const products = new Map<string, ProductDto>();
  await mapLimit([...eans.values()], RESOLVE_CONCURRENCY, async (n) => {
    products.set(n.ean, await resolveProduct(ctx.householdId, n.ean, n.isInstore));
  });

  // 3. Lists: the event's list if it belongs to the household, else the default list.
  const ownLists = new Set(
    (await db.select({ id: shoppingLists.id }).from(shoppingLists).where(eq(shoppingLists.householdId, ctx.householdId))).map((l) => l.id),
  );
  const defaultList = await getDefaultList(db, ctx.householdId);

  const results: ScanResult[] = [];
  for (const event of events) {
    const stored = known.get(event.client_event_id);
    if (stored) {
      results.push(stored.userId === ctx.userId ? (stored.result as ScanResult) : duplicate(event));
      continue;
    }
    const n = normalized.get(event.client_event_id);
    if (!n) {
      results.push({ client_event_id: event.client_event_id, status: "invalid", item: null, product: null });
      continue;
    }
    const listId = event.list_id && ownLists.has(event.list_id) ? event.list_id : defaultList.id;
    const result = await applyScan(ctx, event, n, products.get(n.ean)!, listId);
    known.set(event.client_event_id, { clientEventId: event.client_event_id, userId: ctx.userId, result });
    results.push(result);
  }
  return { results };
}

function duplicate(event: ScanEventInput): ScanResult {
  return { client_event_id: event.client_event_id, status: "duplicate", item: null, product: null };
}

async function applyScan(ctx: HouseholdContext, event: ScanEventInput, n: NormalizedBarcode, product: ProductDto, listId: string): Promise<ScanResult> {
  try {
    return await getDb().transaction(async (tx) => {
      // Reserve the client_event_id first: a concurrent retry waits on the
      // unique index and then sees the stored result.
      const [reserved] = await tx
        .insert(scanEvents)
        .values({
          userId: ctx.userId,
          householdId: ctx.householdId,
          listId,
          ean: n.ean,
          mode: event.mode,
          quantity: event.quantity,
          clientEventId: event.client_event_id,
          scannedAt: new Date(event.scanned_at),
          result: {},
        })
        .onConflictDoNothing({ target: scanEvents.clientEventId })
        .returning({ id: scanEvents.id });
      if (!reserved) throw new ReplayError();

      const { status, item } =
        event.mode === "add" ? await addToList(tx, ctx, listId, n.ean, product, event.quantity) : await removeFromList(tx, ctx, listId, n.ean, event.quantity);

      const result: ScanResult = { client_event_id: event.client_event_id, status, item, product };
      await tx.update(scanEvents).set({ result }).where(eq(scanEvents.id, reserved.id));
      return result;
    });
  } catch (err) {
    if (!(err instanceof ReplayError)) throw err;
    const [row] = await getDb()
      .select({ userId: scanEvents.userId, result: scanEvents.result })
      .from(scanEvents)
      .where(eq(scanEvents.clientEventId, event.client_event_id));
    if (row && row.userId === ctx.userId) return row.result as ScanResult;
    return duplicate(event);
  }
}

class ReplayError extends Error {}

async function addToList(tx: Tx, ctx: HouseholdContext, listId: string, ean: string, product: ProductDto, quantity: number) {
  const [row] = await tx
    .insert(listItems)
    .values({
      listId,
      ean,
      name: product.name,
      quantity,
      category: product.category,
      addedByUserId: ctx.userId,
      needsName: product.needs_name,
    })
    .onConflictDoUpdate({
      target: [listItems.listId, listItems.ean],
      targetWhere: sql`${listItems.status} = 'open' AND ${listItems.ean} IS NOT NULL`,
      set: { quantity: sql`${listItems.quantity} + excluded.quantity` },
    })
    .returning();
  const item = toItemDto(row!);
  // The trigger increments `version` on every update, so version 1 means inserted.
  const status: ScanStatus = row!.version === 1 ? "added" : "incremented";
  await publish(tx, ctx.householdId, itemUpserted(item));
  if (status === "added") await queueNewItemPush(tx, ctx.householdId, ctx.userId, item.name);
  return { status, item };
}

async function removeFromList(tx: Tx, ctx: HouseholdContext, listId: string, ean: string, quantity: number) {
  const [current] = await tx
    .select()
    .from(listItems)
    .where(and(eq(listItems.listId, listId), eq(listItems.ean, ean), eq(listItems.status, "open")))
    .for("update")
    .limit(1);
  if (!current) return { status: "not_on_list" as const, item: null };
  return decrementItem(tx, ctx.householdId, current, quantity);
}

async function decrementItem(tx: Tx, householdId: string, current: ListItemRow, quantity: number) {
  if (current.quantity - quantity <= 0) {
    await tx.delete(listItems).where(eq(listItems.id, current.id));
    await publish(tx, householdId, itemDeleted(current.id, current.listId));
    return { status: "removed" as const, item: toItemDto(current) };
  }
  const [row] = await tx
    .update(listItems)
    .set({ quantity: current.quantity - quantity })
    .where(eq(listItems.id, current.id))
    .returning();
  const item = toItemDto(row!);
  await publish(tx, householdId, itemUpserted(item));
  return { status: "decremented" as const, item };
}

/**
 * POST /v1/scans/{client_event_id}/undo (SPEC §5.3): only the scanner, only
 * within 10 minutes, only once; reverts exactly the quantity change.
 */
export async function undoScan(ctx: HouseholdContext, clientEventId: string, now = new Date()) {
  return getDb().transaction(async (tx) => {
    const [event] = await tx
      .select()
      .from(scanEvents)
      .where(and(eq(scanEvents.clientEventId, clientEventId), eq(scanEvents.userId, ctx.userId), eq(scanEvents.householdId, ctx.householdId)))
      .for("update")
      .limit(1);
    if (!event) throw notFound("Scan");
    if (event.undoneAt) throw conflict("already_undone", "This scan was already undone");
    if (now.getTime() - event.createdAt.getTime() > UNDO_WINDOW_MS) throw conflict("undo_expired", "Scans can only be undone within 10 minutes");

    const result = event.result as ScanResult;
    if (!event.listId || !["added", "incremented", "decremented", "removed"].includes(result.status)) {
      throw conflict("nothing_to_undo", "This scan did not change the list");
    }
    const [current] = await tx
      .select()
      .from(listItems)
      .where(and(eq(listItems.listId, event.listId), eq(listItems.ean, event.ean), eq(listItems.status, "open")))
      .for("update")
      .limit(1);

    let item: ItemDto | null = null;
    let deletedItemId: string | null = null;

    if (result.status === "added" || result.status === "incremented") {
      if (!current) throw conflict("item_changed", "The item is no longer open on the list");
      const out = await decrementItem(tx, ctx.householdId, current, event.quantity);
      if (out.status === "removed") deletedItemId = current.id;
      else item = out.item;
    } else {
      // decremented or removed: put the removed quantity back.
      const restore = result.status === "removed" ? (result.item?.quantity ?? event.quantity) : event.quantity;
      if (current) {
        const [row] = await tx
          .update(listItems)
          .set({ quantity: current.quantity + restore })
          .where(eq(listItems.id, current.id))
          .returning();
        item = toItemDto(row!);
      } else {
        const snapshot = result.item;
        const [row] = await tx
          .insert(listItems)
          .values({
            listId: event.listId,
            ean: event.ean,
            name: snapshot?.name ?? result.product?.name ?? event.ean,
            quantity: restore,
            category: snapshot?.category ?? result.product?.category ?? "sonstiges",
            addedByUserId: snapshot?.added_by_user_id ?? ctx.userId,
            needsName: snapshot?.needs_name ?? false,
          })
          .returning();
        item = toItemDto(row!);
      }
      await publish(tx, ctx.householdId, itemUpserted(item));
    }

    await tx.update(scanEvents).set({ undoneAt: now }).where(eq(scanEvents.id, event.id));
    return { client_event_id: clientEventId, item, deleted_item_id: deletedItemId };
  });
}

/** GET /v1/scans: the household's last scans, newest first. */
export async function scanHistory(ctx: HouseholdContext, limit: number, now = new Date()) {
  const rows = await getDb()
    .select({ event: scanEvents, userName: users.name })
    .from(scanEvents)
    .innerJoin(users, eq(users.id, scanEvents.userId))
    .where(eq(scanEvents.householdId, ctx.householdId))
    .orderBy(desc(scanEvents.createdAt))
    .limit(limit);
  return {
    scans: rows.map(({ event, userName }) => {
      const result = event.result as Partial<ScanResult>;
      const undoableUntil = new Date(event.createdAt.getTime() + UNDO_WINDOW_MS);
      const changed = ["added", "incremented", "decremented", "removed"].includes(result.status ?? "");
      const undoable = event.userId === ctx.userId && !event.undoneAt && changed && undoableUntil > now;
      return {
        id: event.id,
        client_event_id: event.clientEventId,
        user_id: event.userId,
        user_name: userName,
        ean: event.ean,
        mode: event.mode,
        quantity: event.quantity,
        scanned_at: iso(event.scannedAt)!,
        status: (result.status ?? "invalid") as ScanStatus,
        name: result.item?.name ?? result.product?.name ?? null,
        undone_at: iso(event.undoneAt),
        undoable_until: undoable ? undoableUntil.toISOString() : null,
      };
    }),
  };
}
