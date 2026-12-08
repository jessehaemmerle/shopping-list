import { sql } from "drizzle-orm";
import type { DbOrTx } from "../db/client";
import { getSql } from "../db/client";
import type { ItemDto } from "./dto";

/**
 * Live updates (SPEC §6 `/v1/events`). Events are published with
 * `pg_notify` inside the writing transaction, so they are delivered only
 * after commit and reach every backend instance. Each process holds one
 * LISTEN connection and fans out to its open SSE streams.
 */

export type HouseholdEvent =
  | { type: "item.upserted"; data: { item: ItemDto } }
  | { type: "item.deleted"; data: { id: string; list_id: string } }
  | { type: "list.changed"; data: { list_id: string; deleted: boolean } };

type Envelope = { h: string } & HouseholdEvent;
type Listener = (event: HouseholdEvent) => void;

const CHANNEL = "einkauf_events";

export async function publish(db: DbOrTx, householdId: string, event: HouseholdEvent): Promise<void> {
  const payload = JSON.stringify({ h: householdId, ...event } satisfies Envelope);
  await db.execute(sql`select pg_notify(${CHANNEL}, ${payload})`);
}

export const itemUpserted = (item: ItemDto): HouseholdEvent => ({ type: "item.upserted", data: { item } });
export const itemDeleted = (id: string, listId: string): HouseholdEvent => ({ type: "item.deleted", data: { id, list_id: listId } });
export const listChanged = (listId: string, deleted = false): HouseholdEvent => ({ type: "list.changed", data: { list_id: listId, deleted } });

type Hub = {
  listeners: Map<string, Set<Listener>>;
  ready: Promise<void> | null;
  unlisten: (() => Promise<void>) | null;
};
const globalForHub = globalThis as unknown as { __einkaufHub?: Hub };

function hub(): Hub {
  globalForHub.__einkaufHub ??= { listeners: new Map(), ready: null, unlisten: null };
  return globalForHub.__einkaufHub;
}

function ensureListening(): Promise<void> {
  const h = hub();
  h.ready ??= getSql()
    .listen(CHANNEL, (payload) => {
      let envelope: Envelope;
      try {
        envelope = JSON.parse(payload) as Envelope;
      } catch {
        return;
      }
      const set = h.listeners.get(envelope.h);
      if (!set) return;
      const { h: _household, ...event } = envelope;
      for (const listener of set) listener(event as HouseholdEvent);
    })
    .then((meta) => {
      h.unlisten = meta.unlisten;
    })
    .catch((err: unknown) => {
      h.ready = null;
      throw err;
    });
  return h.ready;
}

/** Subscribes to a household's events. Resolves once the LISTEN is active. */
export async function subscribe(householdId: string, listener: Listener): Promise<() => void> {
  await ensureListening();
  const h = hub();
  let set = h.listeners.get(householdId);
  if (!set) {
    set = new Set();
    h.listeners.set(householdId, set);
  }
  set.add(listener);
  return () => {
    const current = h.listeners.get(householdId);
    current?.delete(listener);
    if (current && current.size === 0) h.listeners.delete(householdId);
  };
}

export async function stopListening(): Promise<void> {
  const h = hub();
  const unlisten = h.unlisten;
  h.ready = null;
  h.unlisten = null;
  h.listeners.clear();
  await unlisten?.().catch(() => {});
}
