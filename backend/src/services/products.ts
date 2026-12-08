import { and, eq, inArray, lte, sql } from "drizzle-orm";
import type { DbOrTx } from "../db/client";
import { getDb } from "../db/client";
import { listItems, productOverrides, productRefreshJobs, products, shoppingLists, type Category, type ProductRow } from "../db/schema";
import { badRequest } from "../lib/errors";
import { offLimiter } from "../lib/rate-limit";
import type { HouseholdContext } from "../auth/session";
import { normalizeBarcode } from "./barcode";
import { categoryFromOff } from "./categories";
import { toItemDto, type ProductDto } from "./dto";
import { itemUpserted, publish } from "./events";
import { fetchOffProduct, type OffLookup } from "./off-client";

export const UNKNOWN_PRODUCT_NAME = "Unbekanntes Produkt";
export const INSTORE_PRODUCT_NAME = "Artikel aus der Frischetheke";
export const CACHE_DAYS = 30;
/** Retry delays after a failed lookup (SPEC §5.2 step 4). */
export const RETRY_DELAYS_MS = [60_000, 10 * 60_000, 60 * 60_000] as const;

type Override = { name: string; category: Category | null };

function isFresh(row: ProductRow, now: Date): boolean {
  return row.fetchedAt != null && now.getTime() - row.fetchedAt.getTime() < CACHE_DAYS * 86_400_000;
}

/** Combines cache row, household override and in-store flag into the API view. */
export function productView(ean: string, isInstore: boolean, row: ProductRow | null, override: Override | null): ProductDto {
  const baseName = row?.name ?? null;
  const baseCategory: Category = row?.category ?? "sonstiges";
  if (override) {
    return {
      ean,
      name: override.name,
      brand: row?.brand ?? null,
      quantity_label: row?.quantityLabel ?? null,
      image_url: row?.imageUrl ?? null,
      category: override.category ?? baseCategory,
      source: "override",
      is_instore: isInstore,
      needs_name: false,
    };
  }
  const known = !isInstore && baseName != null;
  return {
    ean,
    name: known ? baseName : isInstore ? INSTORE_PRODUCT_NAME : UNKNOWN_PRODUCT_NAME,
    brand: row?.brand ?? null,
    quantity_label: row?.quantityLabel ?? null,
    image_url: row?.imageUrl ?? null,
    category: baseCategory,
    source: row?.source === "off" && known ? "off" : "none",
    is_instore: isInstore,
    needs_name: !known,
  };
}

async function loadOverride(db: DbOrTx, householdId: string, ean: string): Promise<Override | null> {
  const rows = await db
    .select({ name: productOverrides.name, category: productOverrides.category })
    .from(productOverrides)
    .where(and(eq(productOverrides.householdId, householdId), eq(productOverrides.ean, ean)))
    .limit(1);
  return rows[0] ?? null;
}

async function storeLookup(db: DbOrTx, ean: string, lookup: OffLookup, now: Date): Promise<ProductRow | null> {
  if (lookup.kind === "found") {
    const p = lookup.product;
    const values = {
      ean,
      name: p.name,
      brand: p.brand,
      quantityLabel: p.quantityLabel,
      imageUrl: p.imageUrl,
      offCategories: p.categories,
      category: categoryFromOff(p.categories),
      source: "off" as const,
      fetchedAt: now,
    };
    const [row] = await db.insert(products).values(values).onConflictDoUpdate({ target: products.ean, set: values }).returning();
    return row ?? null;
  }
  if (lookup.kind === "not_found") {
    const values = { ean, name: null, brand: null, quantityLabel: null, imageUrl: null, offCategories: [], category: "sonstiges" as const, source: "none" as const, fetchedAt: now };
    const [row] = await db.insert(products).values(values).onConflictDoUpdate({ target: products.ean, set: values }).returning();
    return row ?? null;
  }
  return null;
}

async function enqueueRefresh(db: DbOrTx, ean: string, now: Date): Promise<void> {
  await db
    .insert(productRefreshJobs)
    .values({ ean, attempts: 0, nextAttemptAt: new Date(now.getTime() + RETRY_DELAYS_MS[0]) })
    .onConflictDoNothing();
}

/**
 * Global product lookup without household data: fresh cache, else Open Food
 * Facts (3 s timeout). On timeout or error the stale cache row (if any) is
 * used and a background retry is queued.
 */
export async function lookupProduct(ean: string, now = new Date()): Promise<ProductRow | null> {
  const db = getDb();
  const [cached] = await db.select().from(products).where(eq(products.ean, ean)).limit(1);
  if (cached && isFresh(cached, now)) return cached;

  const [pending] = await db.select({ ean: productRefreshJobs.ean }).from(productRefreshJobs).where(eq(productRefreshJobs.ean, ean)).limit(1);
  if (pending) return cached ?? null;

  // Instance-wide OFF budget: when exhausted, answer from cache and retry in the background.
  if (!offLimiter.tryConsume("off", 1, now.getTime())) {
    await enqueueRefresh(db, ean, now);
    return cached ?? null;
  }
  const lookup = await fetchOffProduct(ean);
  const stored = await storeLookup(db, ean, lookup, now);
  if (stored) return stored;
  await enqueueRefresh(db, ean, now);
  return cached ?? null;
}

/**
 * Resolves an already normalized EAN for a household (SPEC §5.2 step 4):
 * override → cache (< 30 days) → Open Food Facts. In-store codes are never
 * looked up.
 */
export async function resolveProduct(householdId: string, ean: string, isInstore: boolean): Promise<ProductDto> {
  const override = await loadOverride(getDb(), householdId, ean);
  if (override || isInstore) {
    const [row] = isInstore ? [] : await getDb().select().from(products).where(eq(products.ean, ean)).limit(1);
    return productView(ean, isInstore, row ?? null, override);
  }
  return productView(ean, false, await lookupProduct(ean), null);
}

export async function getProduct(ctx: HouseholdContext, rawEan: string): Promise<ProductDto> {
  const normalized = normalizeBarcode(rawEan);
  if (!normalized) throw badRequest("Invalid EAN", "invalid_ean");
  return resolveProduct(ctx.householdId, normalized.ean, normalized.isInstore);
}

/** PUT /v1/products/{ean}/override: own name/category, renames open items. */
export async function putOverride(ctx: HouseholdContext, rawEan: string, input: { name: string; category?: Category | undefined }): Promise<ProductDto> {
  const normalized = normalizeBarcode(rawEan);
  if (!normalized) throw badRequest("Invalid EAN", "invalid_ean");
  const { ean, isInstore } = normalized;
  const name = input.name.trim();
  if (!name) throw badRequest("Name must not be empty", "validation_failed");

  return getDb().transaction(async (tx) => {
    await tx
      .insert(productOverrides)
      .values({ householdId: ctx.householdId, ean, name, category: input.category ?? null })
      .onConflictDoUpdate({
        target: [productOverrides.householdId, productOverrides.ean],
        set: { name, category: input.category ?? null, updatedAt: new Date() },
      });
    const [row] = isInstore ? [] : await tx.select().from(products).where(eq(products.ean, ean)).limit(1);
    const view = productView(ean, isInstore, row ?? null, { name, category: input.category ?? null });

    const updated = await tx
      .update(listItems)
      .set({ name: view.name, category: view.category, needsName: false })
      .where(
        and(
          eq(listItems.ean, ean),
          eq(listItems.status, "open"),
          inArray(listItems.listId, tx.select({ id: shoppingLists.id }).from(shoppingLists).where(eq(shoppingLists.householdId, ctx.householdId))),
        ),
      )
      .returning();
    for (const item of updated) await publish(tx, ctx.householdId, itemUpserted(toItemDto(item)));
    return view;
  });
}

/**
 * Background job: retries failed Open Food Facts lookups after 1 min, 10 min
 * and 1 h. On success, open items still waiting for a name are renamed in
 * every household without an override.
 */
export async function processRefreshJobs(now = new Date(), batch = 10): Promise<number> {
  const db = getDb();
  const due = await db
    .select()
    .from(productRefreshJobs)
    .where(lte(productRefreshJobs.nextAttemptAt, now))
    .orderBy(productRefreshJobs.nextAttemptAt)
    .limit(batch);
  let processed = 0;
  for (const job of due) {
    // Leave the rest for the next run when the OFF budget is used up.
    if (!offLimiter.tryConsume("off")) break;
    // Claim the job: only one instance continues (moves next_attempt_at forward).
    const claimed = await db
      .update(productRefreshJobs)
      .set({ nextAttemptAt: new Date(now.getTime() + 5 * 60_000) })
      .where(and(eq(productRefreshJobs.ean, job.ean), eq(productRefreshJobs.nextAttemptAt, job.nextAttemptAt)))
      .returning();
    if (!claimed.length) continue;
    processed++;

    const lookup = await fetchOffProduct(job.ean);
    if (lookup.kind === "error") {
      const attempts = job.attempts + 1;
      const delay = RETRY_DELAYS_MS[attempts];
      if (delay === undefined) {
        await db.delete(productRefreshJobs).where(eq(productRefreshJobs.ean, job.ean));
      } else {
        await db
          .update(productRefreshJobs)
          .set({ attempts, nextAttemptAt: new Date(now.getTime() + delay) })
          .where(eq(productRefreshJobs.ean, job.ean));
      }
      continue;
    }

    await db.transaction(async (tx) => {
      const row = await storeLookup(tx, job.ean, lookup, now);
      await tx.delete(productRefreshJobs).where(eq(productRefreshJobs.ean, job.ean));
      if (!row?.name) return;
      const updated = await tx
        .update(listItems)
        .set({ name: row.name, category: row.category, needsName: false })
        .where(
          and(
            eq(listItems.ean, job.ean),
            eq(listItems.needsName, true),
            eq(listItems.status, "open"),
            // Qualified explicitly: bare column names would bind to the subquery tables.
            sql`not exists (select 1 from product_overrides po join shopping_lists sl on sl.household_id = po.household_id where sl.id = "list_items"."list_id" and po.ean = "list_items"."ean")`,
          ),
        )
        .returning();
      for (const item of updated) {
        const [list] = await tx.select({ householdId: shoppingLists.householdId }).from(shoppingLists).where(eq(shoppingLists.id, item.listId));
        if (list) await publish(tx, list.householdId, itemUpserted(toItemDto(item)));
      }
    });
  }
  return processed;
}

/** GET /v1/products/unknown: EANs on the household's lists that still need a name. */
export async function unknownProducts(ctx: HouseholdContext) {
  const rows = await getDb()
    .select({
      ean: listItems.ean,
      lastScannedAt: sql<Date>`max(${listItems.updatedAt})`.mapWith((v: string | Date) => new Date(v)),
    })
    .from(listItems)
    .innerJoin(shoppingLists, eq(shoppingLists.id, listItems.listId))
    .where(and(eq(shoppingLists.householdId, ctx.householdId), eq(listItems.needsName, true), sql`${listItems.ean} is not null`))
    .groupBy(listItems.ean)
    .orderBy(sql`max(${listItems.updatedAt}) desc`)
    .limit(200);
  return {
    products: rows.map((r) => ({
      ean: r.ean!,
      is_instore: r.ean!.length === 13 && r.ean!.startsWith("2"),
      last_scanned_at: r.lastScannedAt.toISOString(),
    })),
  };
}

